package com.iptvde.app

import org.json.JSONObject

enum class Section { HOME, LIVE, MOVIES, SERIES, FAVORITES }

enum class EntryType { LIVE, MOVIE, SERIES, EPISODE }

data class Category(val id: String, val name: String)

data class Entry(
    val type: EntryType,
    val id: String,
    val name: String,
    val icon: String?,
    val categoryId: String,
    val ext: String?,
    /** Tage Archiv (Timeshift) beim Anbieter, 0 = kein Archiv */
    val archiveDays: Int = 0,
    /** EPG-Kennung, die der Anbieter mitliefert */
    val epgId: String? = null,
    /** Zeitpunkt, wann der Inhalt beim Anbieter hinzugefügt wurde (ms) */
    val added: Long = 0,
    /** bei Folgen: ID der Serie */
    val seriesId: String? = null,
    /** Erscheinungsjahr (0 = unbekannt) */
    val year: Int = 0,
    /** Bewertung 0–10 (0 = unbekannt) */
    val rating: Double = 0.0,
    /** Genre(s), falls der Anbieter sie mitliefert */
    val genre: String? = null
) {
    val key: String get() = "${type.name}:$id"

    fun toJson(): JSONObject = JSONObject()
        .put("type", type.name)
        .put("id", id)
        .put("name", name)
        .put("icon", icon ?: "")
        .put("cat", categoryId)
        .put("ext", ext ?: "")
        .put("arch", archiveDays)
        .put("epg", epgId ?: "")
        .put("add", added)
        .put("sid", seriesId ?: "")
        .put("yr", year)
        .put("rt", rating)
        .put("gn", genre ?: "")

    companion object {
        fun fromJson(o: JSONObject): Entry? = try {
            Entry(
                EntryType.valueOf(o.getString("type")),
                o.getString("id"),
                o.optString("name"),
                o.optString("icon").ifBlank { null },
                o.optString("cat"),
                o.optString("ext").ifBlank { null },
                o.optInt("arch", 0),
                o.optString("epg").ifBlank { null },
                o.optLong("add", 0L),
                o.optString("sid").ifBlank { null },
                o.optInt("yr", 0),
                o.optDouble("rt", 0.0).let { if (it.isNaN()) 0.0 else it },
                o.optString("gn").ifBlank { null }
            )
        } catch (e: Exception) {
            null
        }
    }
}

/** Ein Eintrag in der Wiedergabeliste des Players. */
data class PlayItem(
    val title: String,
    val url: String,
    val entry: Entry? = null,
    /** Position merken (Weiterschauen) */
    val resume: Boolean = false,
    /** Startposition in ms */
    val startMs: Long = 0,
    /** Anzeigename für "Weiterschauen" */
    val label: String? = null,
    val cover: String? = null,
    val seriesName: String? = null
)

/** Zusatzinfos für eine Kachel: Textzeile, Fortschritt in %, gesehen. */
data class TileInfo(val text: String? = null, val progress: Int? = null, val done: Boolean = false, val time: String? = null)

/** Gespeicherter Wiedergabestand. */
data class Resume(
    val entry: Entry,
    val pos: Long,
    val dur: Long,
    val time: Long,
    val done: Boolean,
    val label: String,
    val seriesName: String?,
    val cover: String?
) {
    val percent: Int get() = if (dur > 0) ((pos * 100) / dur).toInt().coerceIn(0, 100) else 0

    fun toJson(): JSONObject = JSONObject()
        .put("e", entry.toJson()).put("p", pos).put("d", dur).put("t", time)
        .put("x", done).put("l", label).put("s", seriesName ?: "").put("c", cover ?: "")

    companion object {
        fun fromJson(o: JSONObject): Resume? {
            val e = o.optJSONObject("e")?.let { Entry.fromJson(it) } ?: return null
            return Resume(
                e, o.optLong("p"), o.optLong("d"), o.optLong("t"), o.optBoolean("x"),
                o.optString("l").ifBlank { e.name }, o.optString("s").ifBlank { null },
                o.optString("c").ifBlank { null }
            )
        }
    }
}

/** Wiedergabeliste, die an den Player übergeben wird (zu groß für Intent-Extras). */
object PlayerQueue {
    var items: List<PlayItem> = emptyList()
    var index: Int = 0
    var isLive: Boolean = false
    /** wird bei jeder neuen Liste erhöht – so merkt der Player, dass er neu laden muss */
    var version: Int = 0
    /** zuletzt gespielte Live-Senderliste (für "Zurück zu Live" mit Umschalten) */
    var lastLive: List<PlayItem> = emptyList()

    fun set(items: List<PlayItem>, index: Int, isLive: Boolean) {
        this.items = items
        this.index = index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        this.isLive = isLive
        if (isLive && items.size > 1) lastLive = items
        version++
    }
}
