package com.iptvde.app

import android.content.Context
import org.json.JSONArray

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("iptvde", Context.MODE_PRIVATE)

    private fun str(key: String, def: String = "") = sp.getString(key, def) ?: def
    private fun put(key: String, value: String) = sp.edit().putString(key, value).apply()
    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun putBool(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()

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
        get() = bool("liveHls", false)
        set(v) = putBool("liveHls", v)

    // ---------- EPG ----------
    var epgUrl: String
        get() = str("epgUrl", DEFAULT_EPG)
        set(v) = put("epgUrl", v)

    // ---------- Senderprüfung / Duplikate ----------
    var hideDead: Boolean
        get() = bool("hideDead", true)
        set(v) = putBool("hideDead", v)
    var dedupe: Boolean
        get() = bool("dedupe", true)
        set(v) = putBool("dedupe", v)

    /** Stream-IDs, die bei der letzten Prüfung nicht funktioniert haben. */
    var deadIds: Set<String>
        get() = HashSet(sp.getStringSet("deadIds", emptySet()) ?: emptySet())
        set(v) = sp.edit().putStringSet("deadIds", HashSet(v)).apply()
    var lastCheck: Long
        get() = sp.getLong("lastCheck", 0L)
        set(v) = sp.edit().putLong("lastCheck", v).apply()

    // ---------- vom Server gelesen ----------
    var serverTz: String
        get() = str("serverTz", "Europe/Berlin")
        set(v) = put("serverTz", v)
    var maxConn: Int
        get() = sp.getInt("maxConn", 1)
        set(v) = sp.edit().putInt("maxConn", v).apply()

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
        const val DEFAULT_EPG = "https://epgshare01.online/epgshare01/epg_ripper_DE1.xml.gz"
    }
}
