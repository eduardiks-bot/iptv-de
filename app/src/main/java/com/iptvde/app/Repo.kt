package com.iptvde.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
    private fun cleaned(d: SectionData, prefs: Prefs): SectionData {
        val extra = prefs.nameStripList
        return SectionData(
            d.categories.map { it.copy(name = Channels.cleanName(it.name, extra)) },
            d.entries.map { it.copy(name = Channels.cleanName(it.name, extra)) }
        )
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

    private suspend fun readDisk(f: File, sig: String, maxAge: Long): SectionData? = withContext(Dispatchers.IO) {
        try {
            if (!f.exists()) return@withContext null
            val o = JSONObject(f.readText())
            if (o.optString("sig") != sig) return@withContext null
            if (System.currentTimeMillis() - o.optLong("time") > maxAge) return@withContext null
            val cats = o.getJSONArray("cats")
            val items = o.getJSONArray("items")
            SectionData(
                (0 until cats.length()).map {
                    val c = cats.getJSONArray(it)
                    Category(c.getString(0), c.getString(1))
                },
                (0 until items.length()).mapNotNull { items.optJSONObject(it)?.let { j -> Entry.fromJson(j) } }
            )
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun writeDisk(f: File, sig: String, d: SectionData) = withContext(Dispatchers.IO) {
        try {
            val cats = JSONArray()
            d.categories.forEach { cats.put(JSONArray().put(it.id).put(it.name)) }
            val items = JSONArray()
            d.entries.forEach { items.put(it.toJson()) }
            val o = JSONObject().put("sig", sig).put("time", System.currentTimeMillis())
                .put("cats", cats).put("items", items)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) {
                tmp.copyTo(f, overwrite = true); tmp.delete()
            }
        } catch (e: Exception) {
        }
    }
}
