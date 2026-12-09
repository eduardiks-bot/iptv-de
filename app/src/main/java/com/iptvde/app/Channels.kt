package com.iptvde.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/** Erkennt gleiche Sender in verschiedenen Qualitäten und filtert nicht funktionierende Sender. */
object Channels {

    private val superscripts = mapOf(
        "ᶠᴴᴰ" to " fhd ", "ᵁᴴᴰ" to " uhd ", "ᴴᴰ" to " hd ", "ˢᴰ" to " sd ",
        "ᴿᴬᵂ" to " raw ", "⁴ᴷ" to " 4k ", "ᴴᴱⱽᶜ" to " hevc "
    )

    /** Wörter, die nur die Qualität/Variante beschreiben, nicht den Sender. */
    private val qualityTokens = setOf(
        "hd", "fhd", "uhd", "sd", "4k", "8k", "hevc", "h265", "h264", "265", "264", "raw",
        "fullhd", "hdr", "50fps", "60fps", "25fps", "1080p", "1080", "720p", "720", "2160p",
        "backup", "bkp", "vip", "de", "ger", "deu", "germany", "deutschland", "eu", "multi", "audio"
    )

    /** Länder-Präfixe wie "DE: ", "|DE| ", "EU | Germany: " */
    private val prefixRe = Regex(
        "^\\s*\\|?\\s*(?:eu\\s*\\|\\s*germany|de|ger|deu|eu|at|ch|dach|germany)\\s*[:|\\-]\\s*"
    )

    private fun tokens(name: String): List<String> {
        var s = name
        superscripts.forEach { (k, v) -> s = s.replace(k, v) }
        s = s.lowercase()
        s = s.replace(Regex("\\[[^\\]]*\\]"), " ").replace(Regex("\\([^)]*\\)"), " ")
        repeat(3) { s = s.replace(prefixRe, "") }
        return s.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    }

    // Zwischenspeicher: dieselben Namen werden sehr oft berechnet (tausende Sender)
    private val baseCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val rankCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** "EU | Germany: Das Erste FHD" -> "daserste" */
    fun baseName(name: String): String = baseCache.getOrPut(name) {
        tokens(name).filter { it !in qualityTokens }.joinToString("")
    }

    /** Höher = bessere Wahl. HD/FHD bevorzugt, HEVC leicht abgewertet (nicht jedes Gerät kann es). */
    fun rank(name: String): Int = rankCache.getOrPut(name) { rankUncached(name) }

    private fun rankUncached(name: String): Int {
        val t = tokens(name).toSet()
        val base = when {
            "fhd" in t || "fullhd" in t || "1080p" in t || "1080" in t -> 5
            "hd" in t || "720p" in t || "720" in t -> 5
            "uhd" in t || "4k" in t || "2160p" in t -> 3
            "sd" in t -> 1
            else -> 2
        }
        val penalty = if ("hevc" in t || "h265" in t || "265" in t || "raw" in t) 1 else 0
        val backup = if ("backup" in t || "bkp" in t) 1 else 0
        return base * 4 - penalty * 2 - backup
    }

    fun groupKey(e: Entry) = baseName(e.name).ifEmpty { e.name.lowercase() }

    /** Wiederkehrende Vorsätze wie "DE| ", "DE: ", "[DE] ", "EU | Germany: " aus Anzeigenamen entfernen. */
    private val cleanPrefix = Regex(
        "^\\s*(?:[\\[(](?:de|ger|deu|ge|eu|germany)[\\])]\\s*[|:\\-]?\\s*" +
            "|\\|\\s*(?:de|ger|deu|eu)\\s*\\|\\s*" +
            "|(?:eu\\s*\\|\\s*germany|de|ger|deu|eu|germany|deutschland|at|ch|dach)\\s*[|:]\\s*" +
            "|(?:de|ger|deu)\\s+-\\s+)",
        RegexOption.IGNORE_CASE
    )
    private val cleanSuffix = Regex("\\s*(?:\\||-|:)\\s*(?:de|ger|deu)\\s*$", RegexOption.IGNORE_CASE)

    fun cleanName(name: String, extra: List<String> = emptyList()): String {
        var s = name
        extra.forEach { w -> s = s.replace(w, " ", ignoreCase = true) }
        repeat(4) { s = s.replace(cleanPrefix, "") }
        s = s.replace(cleanSuffix, "")
        s = s.replace(Regex("\\s{2,}"), " ").trim().trim('|', ':', '-', ' ', '•')
        return s.ifBlank { name.trim() }
    }

    /** Wendet "nur funktionierende" und "nur beste HD-Version" auf die Live-Liste an. */
    @Volatile private var lastInput: Repo.SectionData? = null
    @Volatile private var lastKey: String? = null
    @Volatile private var lastOutput: Repo.SectionData? = null

    /** Ergebnis wiederverwenden, solange sich Liste und Einstellungen nicht geändert haben. */
    fun process(data: Repo.SectionData, prefs: Prefs, applyHidden: Boolean = true): Repo.SectionData {
        val key = "$applyHidden|${prefs.hideDead}|${prefs.dedupe}|${prefs.deadIds.hashCode()}|${prefs.hiddenChannels().keys.hashCode()}|${prefs.hiddenCategories().keys.hashCode()}"
        val cached = lastOutput
        if (cached != null && lastInput === data && lastKey == key) return cached
        return processUncached(data, prefs, applyHidden).also {
            lastInput = data; lastKey = key; lastOutput = it
        }
    }

    private fun processUncached(data: Repo.SectionData, prefs: Prefs, applyHidden: Boolean): Repo.SectionData {
        val dead = prefs.deadIds
        var entries = data.entries
        val hidden = prefs.hiddenChannels().keys
        if (applyHidden && hidden.isNotEmpty()) entries = entries.filter { groupKey(it) !in hidden }
        // ganze Kategorien ausblenden (vor dem Zusammenfassen: Sender in anderen Kategorien bleiben sichtbar)
        val hiddenCats = prefs.hiddenCategoryIds(Section.LIVE)
        if (applyHidden && hiddenCats.isNotEmpty()) entries = entries.filter { it.categoryId !in hiddenCats }
        if (prefs.hideDead && dead.isNotEmpty()) entries = entries.filter { it.id !in dead }

        if (prefs.dedupe) {
            fun score(e: Entry) = (if (e.id in dead) 0 else 1000) + rank(e.name) * 2 + (if (e.archiveDays > 0) 1 else 0)
            val best = LinkedHashMap<String, Entry>()
            for (e in entries) {
                val k = groupKey(e)
                val cur = best[k]
                if (cur == null || score(e) > score(cur)) best[k] = e
            }
            // Jede Kategorie behält den Sender, zeigt aber die beste Version davon.
            entries = entries.map { e ->
                val w = best[groupKey(e)] ?: e
                if (w.id == e.id) e else w.copy(categoryId = e.categoryId)
            }.distinctBy { it.categoryId + "|" + it.id }
        }
        val usedCats = entries.map { it.categoryId }.toSet()
        return Repo.SectionData(data.categories.filter { it.id in usedCats }, entries)
    }

    data class CheckResult(val ok: Int, val dead: Int, val unknown: Int, val aborted: Boolean)

    /**
     * Prüft die Sender. Bei mehreren Versionen eines Senders wird von der besten (HD) abwärts
     * geprüft, bis eine funktioniert. Nur eindeutig tote Sender werden markiert.
     * Häufen sich unklare Antworten (Verbindung belegt), wird abgebrochen statt falsch zu markieren.
     */
    suspend fun check(
        api: XtreamApi,
        prefs: Prefs,
        entries: List<Entry>,
        progress: (done: Int, total: Int) -> Unit
    ): CheckResult = coroutineScope {
        val unique = entries.distinctBy { it.id }
        val groups: List<List<Entry>> = if (prefs.dedupe) {
            unique.groupBy { groupKey(it) }.values.map { g -> g.sortedByDescending { rank(it.name) } }
        } else {
            unique.map { listOf(it) }
        }
        val dead = HashSet(prefs.deadIds)
        val alive = HashSet<String>()
        val done = AtomicInteger(0)
        val unknownInRow = AtomicInteger(0)
        val unknownTotal = AtomicInteger(0)
        val aborted = java.util.concurrent.atomic.AtomicBoolean(false)
        val sem = Semaphore(prefs.maxConn.coerceIn(1, 3))

        groups.map { g ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    for (e in g) {
                        if (aborted.get()) break
                        // Während im Player etwas läuft, nicht prüfen
                        while (PlayerActivity.active || MainActivity.previewActive) delay(3000)
                        when (api.probe(api.urlFor(e))) {
                            XtreamApi.Probe.OK -> {
                                synchronized(dead) { dead.remove(e.id); alive.add(e.id) }
                                unknownInRow.set(0)
                                break
                            }
                            XtreamApi.Probe.DEAD -> {
                                synchronized(dead) { dead.add(e.id) }
                                unknownInRow.set(0)
                            }
                            XtreamApi.Probe.UNKNOWN -> {
                                unknownTotal.incrementAndGet()
                                if (unknownInRow.incrementAndGet() >= 8) aborted.set(true)
                            }
                        }
                    }
                }
                progress(done.incrementAndGet(), groups.size)
            }
        }.awaitAll()

        prefs.deadIds = dead
        if (!aborted.get()) prefs.lastCheck = System.currentTimeMillis()
        val ids = unique.map { it.id }.toSet()
        CheckResult(alive.size, dead.count { it in ids }, unknownTotal.get(), aborted.get())
    }
}
