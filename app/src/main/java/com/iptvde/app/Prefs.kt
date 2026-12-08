package com.iptvde.app

import android.content.Context
import org.json.JSONArray

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("iptvde", Context.MODE_PRIVATE)

    private fun str(key: String, def: String = "") = sp.getString(key, def) ?: def
    private fun put(key: String, value: String) = sp.edit().putString(key, value).apply()

    var server: String
        get() = str("server")
        set(v) = put("server", v)
    var user: String
        get() = str("user")
        set(v) = put("user", v)
    var pass: String
        get() = str("pass")
        set(v) = put("pass", v)

    /** Suchbegriffe für Kategorien, mehrere mit Komma getrennt. */
    var liveFilter: String
        get() = str("liveFilter", DEFAULT_LIVE)
        set(v) = put("liveFilter", v)
    var movieFilter: String
        get() = str("movieFilter", DEFAULT_MOVIES)
        set(v) = put("movieFilter", v)
    var seriesFilter: String
        get() = str("seriesFilter", DEFAULT_SERIES)
        set(v) = put("seriesFilter", v)

    var liveHls: Boolean
        get() = sp.getBoolean("liveHls", false)
        set(v) = sp.edit().putBoolean("liveHls", v).apply()

    val isConfigured: Boolean
        get() = server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()

    // ---------- Favoriten ----------

    fun favorites(): List<Entry> {
        val arr = try {
            JSONArray(str("favorites", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        return (0 until arr.length()).mapNotNull { Entry.fromJson(arr.getJSONObject(it)) }
    }

    fun isFavorite(e: Entry) = favorites().any { it.key == e.key }

    /** @return true, wenn jetzt Favorit */
    fun toggleFavorite(e: Entry): Boolean {
        val list = favorites().toMutableList()
        val existing = list.indexOfFirst { it.key == e.key }
        val nowFav = if (existing >= 0) {
            list.removeAt(existing); false
        } else {
            list.add(e); true
        }
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        put("favorites", arr.toString())
        return nowFav
    }

    companion object {
        const val DEFAULT_LIVE = "EU | Germany"
        const val DEFAULT_MOVIES = "[DE]"
        const val DEFAULT_SERIES = "[GE]"
    }
}
