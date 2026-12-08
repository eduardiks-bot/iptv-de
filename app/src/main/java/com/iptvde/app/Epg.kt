package com.iptvde.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream

/**
 * Lädt ein XMLTV-EPG (auch .gz), ordnet es den Live-Sendern zu
 * und hält nur das Programm der eigenen Sender im Speicher.
 */
object Epg {

    data class Programme(
        val start: Long,
        val stop: Long,
        val title: String,
        val desc: String?,
        /** null = unbekannt (externes EPG), true/false = Angabe des Anbieters */
        val archive: Boolean? = null
    )

    @Volatile private var byChannel: Map<String, List<Programme>> = emptyMap()
    @Volatile private var entryToChannel: Map<String, String> = emptyMap()
    @Volatile private var loadedKey: String? = null
    @Volatile var status: String = ""
        private set

    private val mutex = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun notifyListeners() = main.post { listeners.forEach { it() } }

    fun reset() {
        byChannel = emptyMap()
        entryToChannel = emptyMap()
        loadedKey = null
        status = ""
    }

    fun programmes(e: Entry): List<Programme> {
        val ch = entryToChannel[e.id] ?: return emptyList()
        return byChannel[ch].orEmpty()
    }

    /** Jetzt laufende und nächste Sendung. */
    fun nowNext(e: Entry, now: Long = System.currentTimeMillis()): Pair<Programme?, Programme?> {
        val list = programmes(e)
        val idx = list.indexOfFirst { it.stop > now }
        if (idx < 0) return Pair(null, null)
        val cur = list[idx].takeIf { it.start <= now }
        val next = if (cur != null) list.getOrNull(idx + 1) else list[idx]
        return Pair(cur, next)
    }

    /**
     * Sucht Sendungstitel im ganzen Programm (z. B. "Tatort").
     * Laufende/kommende zuerst, danach vergangene (neueste zuerst).
     */
    fun search(query: String, lives: List<Entry>, limit: Int = 150): List<Pair<Entry, Programme>> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()
        val seen = HashSet<String>()
        val hits = ArrayList<Pair<Entry, Programme>>()
        for (e in lives) {
            val ch = entryToChannel[e.id] ?: continue
            if (!seen.add(ch)) continue // gleicher Sender in mehreren Versionen nur einmal
            byChannel[ch]?.forEach { p -> if (p.title.lowercase().contains(q)) hits += e to p }
        }
        val now = System.currentTimeMillis()
        val upcoming = hits.filter { it.second.stop > now }.sortedBy { it.second.start }
        val past = hits.filter { it.second.stop <= now }.sortedByDescending { it.second.start }
        return (upcoming + past).take(limit)
    }

    suspend fun load(context: Context, prefs: Prefs, lives: List<Entry>, force: Boolean = false) {
        mutex.withLock { loadLocked(context, prefs, lives, force) }
    }

    private suspend fun loadLocked(context: Context, prefs: Prefs, lives: List<Entry>, force: Boolean) {
        val url = prefs.epgUrl.trim()
        if (url.isEmpty()) {
            reset(); notifyListeners(); return
        }
        val key = url + "|" + lives.size + "|" + lives.firstOrNull()?.id
        if (!force && key == loadedKey) return

        withContext(Dispatchers.IO) {
            try {
                val file = File(context.cacheDir, "epg_cache.dat")
                val maxAge = 12L * 60 * 60 * 1000
                val urlFile = File(context.cacheDir, "epg_cache.url")
                val sameUrl = urlFile.exists() && urlFile.readText() == url
                if (force || !file.exists() || !sameUrl || System.currentTimeMillis() - file.lastModified() > maxAge) {
                    status = "EPG wird heruntergeladen …"; notifyListeners()
                    try {
                        download(url, file)
                        urlFile.writeText(url)
                    } catch (e: Exception) {
                        if (!file.exists() || !sameUrl) throw e // alte Datei weiterverwenden, wenn vorhanden
                    }
                }
                status = "EPG wird eingelesen …"; notifyListeners()
                parse(file, lives)
                loadedKey = key
                val matched = lives.count { entryToChannel.containsKey(it.id) }
                status = "EPG: $matched von ${lives.size} Sendern zugeordnet"
            } catch (e: Exception) {
                status = "EPG konnte nicht geladen werden: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        notifyListeners()
    }

    private fun download(url: String, target: File) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        val conn = Net.open(url, connectTimeout = 20_000, readTimeout = 120_000)
        try {
            if (conn.responseCode !in 200..299) throw java.io.IOException("HTTP ${conn.responseCode}")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) } }
        } finally {
            conn.disconnect()
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true); tmp.delete()
        }
    }

    private fun parse(file: File, lives: List<Entry>) {
        val raw = BufferedInputStream(FileInputStream(file), 64 * 1024)
        raw.mark(4)
        val b1 = raw.read()
        val b2 = raw.read()
        raw.reset()
        val input = if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(raw, 64 * 1024) else raw

        val now = System.currentTimeMillis()
        val from = now - 8L * 24 * 3600 * 1000
        val to = now + 3L * 24 * 3600 * 1000

        val idsLower = HashMap<String, String>()          // kleingeschriebene ID -> ID
        val nameToId = HashMap<String, String>()          // normalisierter Name -> ID
        var needed: Set<String>? = null
        var mapping: Map<String, String> = emptyMap()
        val result = HashMap<String, MutableList<Programme>>()

        val fmtZ = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val fmtUtc = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun time(s: String?): Long? {
            if (s.isNullOrBlank()) return null
            val t = s.trim()
            return try {
                if (t.length > 14) fmtZ.parse(t)?.time else fmtUtc.parse(t)?.time
            } catch (e: Exception) {
                null
            }
        }

        fun computeMapping() {
            val m = HashMap<String, String>()
            for (e in lives) {
                val byId = e.epgId?.lowercase()?.let { idsLower[it] }
                val ch = byId ?: nameToId[Channels.baseName(e.name)]
                if (ch != null) m[e.id] = ch.lowercase()
            }
            mapping = m
            needed = m.values.toSet()
        }

        input.use { stream ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(stream, null)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "channel" -> {
                            val id = parser.getAttributeValue(null, "id").orEmpty()
                            if (id.isNotEmpty()) {
                                idsLower[id.lowercase()] = id
                                // auch die ID selbst als Name nutzen: "Das.Erste.de" -> "daserste"
                                val idName = id.replace(Regex("\\.(de|at|ch|deu|ger)$", RegexOption.IGNORE_CASE), "")
                                    .replace('.', ' ')
                                Channels.baseName(idName).takeIf { it.isNotEmpty() }?.let { nameToId.getOrPut(it) { id } }
                            }
                            readChannel(parser) { name ->
                                if (id.isNotEmpty()) {
                                    Channels.baseName(name).takeIf { it.isNotEmpty() }?.let { nameToId.getOrPut(it) { id } }
                                }
                            }
                        }
                        "programme" -> {
                            if (needed == null) computeMapping()
                            val ch = parser.getAttributeValue(null, "channel")?.lowercase()
                            if (ch != null && needed!!.contains(ch)) {
                                val start = time(parser.getAttributeValue(null, "start"))
                                val stop = time(parser.getAttributeValue(null, "stop"))
                                if (start != null && stop != null && stop >= from && start <= to) {
                                    val (title, desc) = readProgramme(parser)
                                    result.getOrPut(ch) { ArrayList() }
                                        .add(Programme(start, stop, title.ifBlank { "Sendung" }, desc))
                                } else {
                                    skip(parser)
                                }
                            } else {
                                skip(parser)
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        if (needed == null) computeMapping()
        result.values.forEach { list -> list.sortBy { it.start } }
        byChannel = result
        entryToChannel = mapping
    }

    private fun readChannel(parser: XmlPullParser, onName: (String) -> Unit) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "display-name") {
                        onName(parser.nextText())
                    } else depth++
                }
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private fun readProgramme(parser: XmlPullParser): Pair<String, String?> {
        var title = ""
        var desc: String? = null
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "title" -> {
                        val t = parser.nextText()
                        if (title.isEmpty()) title = t.trim()
                    }
                    "desc" -> {
                        val d = parser.nextText()
                        if (desc == null) desc = d.trim().take(500)
                    }
                    else -> depth++
                }
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return Pair(title, desc)
            }
        }
        return Pair(title, desc)
    }

    private fun skip(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }
}
