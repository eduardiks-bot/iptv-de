package com.iptvde.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Hält die Listen im Speicher und zusätzlich als Datei,
 * damit die App beim nächsten Start sofort etwas anzeigt.
 */
object Repo {
    class SectionData(val categories: List<Category>, val entries: List<Entry>)

    private val cache = mutableMapOf<Section, SectionData>()
    private const val MAX_AGE = 6L * 60 * 60 * 1000

    fun peek(section: Section): SectionData? = cache[section]

    /** Nur den Speicher leeren (z. B. wenn sich die Namensbereinigung geändert hat). */
    fun clearMemory() = cache.clear()

    /** Anzeigenamen von Kategorien und Einträgen bereinigen ("DE| " usw.). */
    private suspend fun cleaned(d: SectionData, prefs: Prefs): SectionData = withContext(Dispatchers.Default) {
        val extra = prefs.nameStripList
        val names = HashMap<String, String>() // gleiche Namen nur einmal bereinigen
        fun c(n: String) = names.getOrPut(n) { Channels.cleanName(n, extra) }
        val result = SectionData(
            d.categories.map { it.copy(name = c(it.name)) },
            d.entries.map { it.copy(name = c(it.name)) }
        )
        // Gruppierung für Duplikate schon jetzt im Hintergrund vorberechnen
        result.entries.forEach { if (it.type == EntryType.LIVE) { Channels.baseName(it.name); Channels.rank(it.name) } }
        result
    }

    fun clear(context: Context) {
        cache.clear()
        Section.values().forEach { file(context, it).delete() }
    }

    private fun file(context: Context, s: Section) = File(context.filesDir, "list_${s.name}.json")

    private fun filterFor(prefs: Prefs, section: Section) = when (section) {
        Section.LIVE -> prefs.liveFilter
        Section.MOVIES -> prefs.movieFilter
        else -> prefs.seriesFilter
    }

    suspend fun load(context: Context, api: XtreamApi, prefs: Prefs, section: Section, force: Boolean = false): SectionData {
        if (!force) cache[section]?.let { return it }
        val filter = filterFor(prefs, section)
        val sig = "v2|" + prefs.server + "|" + prefs.user + "|" + filter
        val f = file(context, section)
        if (!force) readDisk(f, sig, MAX_AGE)?.let { val c = cleaned(it, prefs); cache[section] = c; return c }
        return try {
            val raw = api.loadSection(section, filter)
            writeDisk(f, sig, raw)
            cleaned(raw, prefs).also { cache[section] = it }
        } catch (e: Exception) {
            // ohne Netz: alte Liste anzeigen, egal wie alt
            readDisk(f, sig, Long.MAX_VALUE)?.let { cleaned(it, prefs) }?.also { cache[section] = it } ?: throw e
        }
    }

    /*
     * Lesen und Schreiben als Datenstrom (JsonReader/JsonWriter) statt als ein riesiger Text:
     * braucht nur einen Bruchteil des Arbeitsspeichers – wichtig für TV-Boxen mit wenig RAM.
     */

    private suspend fun readDisk(f: File, sig: String, maxAge: Long): SectionData? = withContext(Dispatchers.IO) {
        if (!f.exists()) null else try {
            val r = JsonReader(BufferedReader(InputStreamReader(FileInputStream(f), Charsets.UTF_8), 64 * 1024))
            try {
                parseCache(r, sig, maxAge)
            } finally {
                r.close()
            }
        } catch (e: Throwable) {
            null // auch OutOfMemoryError: dann lieber neu vom Server laden
        }
    }

    /** Liest die Datei; null, wenn sie nicht passt oder zu alt ist. */
    private fun parseCache(r: JsonReader, sig: String, maxAge: Long): SectionData? {
        var fileSig = ""
        val cats = ArrayList<Category>()
        val items = ArrayList<Entry>()
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "sig" -> {
                    fileSig = r.nextString()
                    if (fileSig != sig) return null
                }
                "time" -> {
                    val time = r.nextLong()
                    if (System.currentTimeMillis() - time > maxAge) return null
                }
                "cats" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                        r.beginArray()
                        val id = r.nextString()
                        val name = r.nextString()
                        while (r.hasNext()) r.skipValue()
                        r.endArray()
                        cats += Category(id, name)
                    }
                    r.endArray()
                }
                "items" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                        val e = readEntry(r)
                        if (e != null) items += e
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        return if (fileSig == sig) SectionData(cats, items) else null
    }

    private fun JsonReader.str(): String? {
        if (peek() == JsonToken.NULL) { nextNull(); return null }
        return nextString()
    }

    private fun readEntry(r: JsonReader): Entry? {
        var type: EntryType? = null
        var id: String? = null
        var name = ""
        var icon: String? = null
        var cat = ""
        var ext: String? = null
        var arch = 0
        var epg: String? = null
        var added = 0L
        var sid: String? = null
        var year = 0
        var rating = 0.0
        var genre: String? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "type" -> type = r.str()?.let { runCatching { EntryType.valueOf(it) }.getOrNull() }
                "id" -> id = r.str()
                "name" -> name = r.str().orEmpty()
                "icon" -> icon = r.str()?.ifBlank { null }
                "cat" -> cat = r.str().orEmpty()
                "ext" -> ext = r.str()?.ifBlank { null }
                "arch" -> arch = r.str()?.toIntOrNull() ?: 0
                "epg" -> epg = r.str()?.ifBlank { null }
                "add" -> added = r.str()?.toLongOrNull() ?: 0L
                "sid" -> sid = r.str()?.ifBlank { null }
                "yr" -> year = r.str()?.toIntOrNull() ?: 0
                "rt" -> rating = r.str()?.toDoubleOrNull()?.takeIf { !it.isNaN() } ?: 0.0
                "gn" -> genre = r.str()?.ifBlank { null }
                else -> r.skipValue()
            }
        }
        r.endObject()
        val t = type ?: return null
        val i = id ?: return null
        return Entry(t, i, name, icon, cat, ext, arch, epg, added, sid, year, rating, genre)
    }

    private suspend fun writeDisk(f: File, sig: String, d: SectionData): Unit = withContext(Dispatchers.IO) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            val w = JsonWriter(BufferedWriter(OutputStreamWriter(FileOutputStream(tmp), Charsets.UTF_8), 64 * 1024))
            try {
                w.beginObject()
                w.name("sig").value(sig)
                w.name("time").value(System.currentTimeMillis())
                w.name("cats").beginArray()
                d.categories.forEach { w.beginArray().value(it.id).value(it.name).endArray() }
                w.endArray()
                w.name("items").beginArray()
                d.entries.forEach { e ->
                    w.beginObject()
                    w.name("type").value(e.type.name)
                    w.name("id").value(e.id)
                    w.name("name").value(e.name)
                    w.name("icon").value(e.icon ?: "")
                    w.name("cat").value(e.categoryId)
                    w.name("ext").value(e.ext ?: "")
                    w.name("arch").value(e.archiveDays.toLong())
                    w.name("epg").value(e.epgId ?: "")
                    w.name("add").value(e.added)
                    w.name("sid").value(e.seriesId ?: "")
                    w.name("yr").value(e.year.toLong())
                    w.name("rt").value(e.rating)
                    w.name("gn").value(e.genre ?: "")
                    w.endObject()
                }
                w.endArray()
                w.endObject()
            } finally {
                w.close()
            }
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true)
                tmp.delete()
            } else {
                Unit
            }
        } catch (e: Throwable) {
            tmp.delete()
        }
        Unit
    }
}
