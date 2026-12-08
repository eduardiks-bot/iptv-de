package com.iptvde.app

import org.json.JSONObject

enum class Section { LIVE, MOVIES, SERIES, FAVORITES }

enum class EntryType { LIVE, MOVIE, SERIES, EPISODE }

data class Category(val id: String, val name: String)

data class Entry(
    val type: EntryType,
    val id: String,
    val name: String,
    val icon: String?,
    val categoryId: String,
    val ext: String?
) {
    val key: String get() = "${type.name}:$id"

    fun toJson(): JSONObject = JSONObject()
        .put("type", type.name)
        .put("id", id)
        .put("name", name)
        .put("icon", icon ?: "")
        .put("cat", categoryId)
        .put("ext", ext ?: "")

    companion object {
        fun fromJson(o: JSONObject): Entry? = try {
            Entry(
                EntryType.valueOf(o.getString("type")),
                o.getString("id"),
                o.optString("name"),
                o.optString("icon").ifBlank { null },
                o.optString("cat"),
                o.optString("ext").ifBlank { null }
            )
        } catch (e: Exception) {
            null
        }
    }
}

data class PlayItem(val title: String, val url: String)

/** Wiedergabeliste, die an den Player übergeben wird (zu groß für Intent-Extras). */
object PlayerQueue {
    var items: List<PlayItem> = emptyList()
    var index: Int = 0
    var isLive: Boolean = false

    fun set(items: List<PlayItem>, index: Int, isLive: Boolean) {
        this.items = items
        this.index = index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        this.isLive = isLive
    }
}
