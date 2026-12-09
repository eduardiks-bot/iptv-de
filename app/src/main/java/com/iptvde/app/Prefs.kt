package com.iptvde.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Profile(val id: String, val name: String)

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
    /** Automatische Prüfung – standardmäßig AUS, weil sie bei 1-Verbindungs-Zugängen andere Geräte blockiert */
    var autoCheck: Boolean
        get() = bool("autoCheck2", false)
        set(v) = putBool("autoCheck2", v)

    /** Selbst ausgeblendete Sender: Gruppenschlüssel -> Anzeigename */
    fun hiddenChannels(): Map<String, String> {
        val o = try { JSONObject(str("hiddenChannels", "{}")) } catch (e: Exception) { JSONObject() }
        val m = LinkedHashMap<String, String>()
        o.keys().forEach { k -> m[k] = o.optString(k) }
        return m
    }

    fun setHiddenChannels(m: Map<String, String>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        put("hiddenChannels", o.toString())
    }

    fun hideChannel(key: String, name: String) = setHiddenChannels(hiddenChannels() + (key to name))

    /** Ausgeblendete Kategorien: "LIVE:12" -> Anzeigename */
    fun hiddenCategories(): Map<String, String> {
        val o = try { JSONObject(str("hiddenCategories", "{}")) } catch (e: Exception) { JSONObject() }
        val m = LinkedHashMap<String, String>()
        o.keys().forEach { k -> m[k] = o.optString(k) }
        return m
    }

    fun setHiddenCategories(m: Map<String, String>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        put("hiddenCategories", o.toString())
    }

    fun hideCategory(section: Section, c: Category) =
        setHiddenCategories(hiddenCategories() + ("${section.name}:${c.id}" to c.name))

    /** IDs der ausgeblendeten Kategorien eines Bereichs */
    fun hiddenCategoryIds(section: Section): Set<String> {
        val prefix = section.name + ":"
        return hiddenCategories().keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
    }

    /** Zusätzliche Wörter/Zeichen, die aus allen Namen entfernt werden (Komma-getrennt). */
    var nameStrip: String
        get() = str("nameStrip", "")
        set(v) = put("nameStrip", v)

    val nameStripList: List<String>
        get() = nameStrip.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    /** Stream-IDs, die bei der letzten Prüfung nicht funktioniert haben. */
    var deadIds: Set<String>
        get() = HashSet(sp.getStringSet("deadIds", emptySet()) ?: emptySet())
        set(v) = sp.edit().putStringSet("deadIds", HashSet(v)).apply()
    var lastCheck: Long
        get() = sp.getLong("lastCheck", 0L)
        set(v) = sp.edit().putLong("lastCheck", v).apply()

    /** Fernseher: Live-Vorschau des markierten Senders */
    var tvPreview: Boolean
        get() = bool("tvPreview", true)
        set(v) = putBool("tvPreview", v)

    // ---------- Start / Updates ----------
    var autoStartLast: Boolean
        get() = bool("autoStartLast", false)
        set(v) = putBool("autoStartLast", v)
    var autoUpdate: Boolean
        get() = bool("autoUpdate", true)
        set(v) = putBool("autoUpdate", v)
    var lastUpdateCheck: Long
        get() = sp.getLong("lastUpdateCheck", 0L)
        set(v) = sp.edit().putLong("lastUpdateCheck", v).apply()

    // ---------- vom Server gelesen ----------
    var serverTz: String
        get() = str("serverTz", "Europe/Berlin")
        set(v) = put("serverTz", v)
    var maxConn: Int
        get() = sp.getInt("maxConn", 1)
        set(v) = sp.edit().putInt("maxConn", v).apply()

    /**
     * Einmalige Korrektur: Ältere Versionen haben bei belegter Verbindung funktionierende Sender
     * als "tot" markiert. Diese Liste wird einmal gelöscht.
     */
    fun migrate() {
        if (!sp.getBoolean("deadReset2", false)) {
            sp.edit().putStringSet("deadIds", emptySet()).putLong("lastCheck", 0L).putBoolean("deadReset2", true).apply()
        }
    }

    val isConfigured: Boolean
        get() = server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()

    // ================= Profile =================

    var profileId: String
        get() = str("profile", "p1")
        set(v) = put("profile", v)

    fun profiles(): List<Profile> {
        val arr = try {
            JSONArray(str("profiles", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        val list = (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            Profile(o.optString("id"), o.optString("name"))
        }.filter { it.id.isNotBlank() }
        return if (list.none { it.id == "p1" }) listOf(Profile("p1", "Standard")) + list else list
    }

    private fun saveProfiles(list: List<Profile>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        put("profiles", arr.toString())
    }

    val currentProfile: Profile
        get() = profiles().firstOrNull { it.id == profileId } ?: profiles().first()

    fun addProfile(name: String): Profile {
        val p = Profile("p" + System.currentTimeMillis(), name.ifBlank { "Profil" })
        saveProfiles(profiles() + p)
        return p
    }

    fun renameProfile(id: String, name: String) {
        saveProfiles(profiles().map { if (it.id == id) it.copy(name = name.ifBlank { it.name }) else it })
    }

    fun deleteProfile(id: String) {
        if (id == "p1") return
        saveProfiles(profiles().filter { it.id != id })
        sp.edit().remove(pk("favorites", id)).remove(pk("resume", id)).remove(pk("lastChannel", id)).apply()
        if (profileId == id) profileId = "p1"
        resumeCacheKey = null
    }

    /** Schlüssel je Profil. Das Standardprofil nutzt die alten Schlüssel (Daten bleiben erhalten). */
    private fun pk(base: String, pid: String = profileId) = if (pid == "p1") base else "${base}_$pid"

    // ================= Favoriten =================

    fun favorites(): List<Entry> {
        val arr = try {
            JSONArray(str(pk("favorites"), "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        val strip = nameStripList
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> Entry.fromJson(o) } }
            .map { it.copy(name = Channels.cleanName(it.name, strip)) }
    }

    private fun saveFavorites(list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        put(pk("favorites"), arr.toString())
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
        saveFavorites(list)
        return nowFav
    }

    /** Favorit innerhalb seiner Art (Sender / Filme …) nach vorne (-1) oder hinten (+1) schieben. */
    fun moveFavorite(e: Entry, delta: Int) {
        val list = favorites().toMutableList()
        val i = list.indexOfFirst { it.key == e.key }
        if (i < 0) return
        val sameType = list.indices.filter { list[it].type == e.type }
        val posInType = sameType.indexOf(i)
        val target = sameType.getOrNull(posInType + delta) ?: return
        val tmp = list[i]; list[i] = list[target]; list[target] = tmp
        saveFavorites(list)
    }

    // ================= Weiterschauen =================

    private fun resumeMap(): MutableMap<String, Resume> {
        val k = pk("resume")
        if (resumeCacheKey == k) resumeCache?.let { return it }
        val map = LinkedHashMap<String, Resume>()
        try {
            val o = JSONObject(str(k, "{}"))
            o.keys().forEach { key -> o.optJSONObject(key)?.let { Resume.fromJson(it) }?.let { map[key] = it } }
        } catch (e: Exception) {
        }
        resumeCacheKey = k
        resumeCache = map
        return map
    }

    private fun persistResume(map: MutableMap<String, Resume>) {
        if (map.size > 400) {
            val keep = map.values.sortedByDescending { it.time }.take(300).map { it.entry.key }.toSet()
            map.keys.retainAll(keep)
        }
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v.toJson()) }
        put(pk("resume"), o.toString())
    }

    fun resumeFor(e: Entry): Resume? = resumeMap()[e.key]

    fun saveResume(item: PlayItem, pos: Long, dur: Long) {
        val e = item.entry ?: return
        if (!item.resume || dur <= 0) return
        val done = pos >= dur * 0.93
        val map = resumeMap()
        val existing = map[e.key]
        if (!done && pos < 20_000 && existing == null) return
        map[e.key] = Resume(
            e, if (done) 0 else pos, dur, System.currentTimeMillis(), done,
            item.label ?: e.name, item.seriesName ?: existing?.seriesName, item.cover ?: existing?.cover ?: e.icon
        )
        persistResume(map)
    }

    fun markDone(item: PlayItem) {
        val e = item.entry ?: return
        if (!item.resume) return
        val map = resumeMap()
        val existing = map[e.key]
        map[e.key] = Resume(
            e, 0, existing?.dur ?: 1, System.currentTimeMillis(), true,
            item.label ?: e.name, item.seriesName ?: existing?.seriesName, item.cover ?: existing?.cover ?: e.icon
        )
        persistResume(map)
    }

    fun setWatched(e: Entry, watched: Boolean) {
        val map = resumeMap()
        if (!watched) {
            map.remove(e.key)
        } else {
            val ex = map[e.key]
            map[e.key] = Resume(e, 0, ex?.dur ?: 1, System.currentTimeMillis(), true, ex?.label ?: e.name, ex?.seriesName, ex?.cover ?: e.icon)
        }
        persistResume(map)
    }

    /** Angefangene Filme und Folgen, neueste zuerst. */
    fun continueList(): List<Resume> =
        resumeMap().values.filter { !it.done && it.pos > 0 }.sortedByDescending { it.time }

    /** Alle Stände (z. B. für eine Serie). */
    fun allResume(): Collection<Resume> = resumeMap().values

    // ================= Letzter Sender =================

    var lastChannel: Entry?
        get() = try {
            str(pk("lastChannel")).takeIf { it.isNotBlank() }?.let { Entry.fromJson(JSONObject(it)) }
        } catch (e: Exception) {
            null
        }
        set(v) = put(pk("lastChannel"), v?.toJson()?.toString() ?: "")

    // ================= Sichern / Übertragen =================

    /** Alle Einstellungen als JSON (Profile, Favoriten, Weiterschauen, Filter, ausgeblendete Sender …). */
    fun exportAll(includeLogin: Boolean): String {
        val skip = setOf("lastUpdateCheck") + if (includeLogin) emptySet() else setOf("server", "user", "pass")
        val data = JSONObject()
        for ((k, v) in sp.all) {
            if (k in skip || v == null) continue
            val o = JSONObject()
            when (v) {
                is String -> o.put("t", "s").put("v", v)
                is Boolean -> o.put("t", "b").put("v", v)
                is Int -> o.put("t", "i").put("v", v)
                is Long -> o.put("t", "l").put("v", v)
                is Float -> o.put("t", "f").put("v", v.toDouble())
                is Set<*> -> o.put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                else -> continue
            }
            data.put(k, o)
        }
        return JSONObject()
            .put("app", "IPTV-DE")
            .put("version", 1)
            .put("created", System.currentTimeMillis())
            .put("data", data)
            .toString()
    }

    /**
     * Übernimmt eine Sicherung. Vorhandene Werte mit gleichem Namen werden überschrieben.
     * @return Kurzbeschreibung oder Fehlertext
     */
    fun importAll(json: String): Result<String> = try {
        val root = JSONObject(json)
        require(root.optString("app") == "IPTV-DE") { "Das ist keine IPTV-DE-Sicherung." }
        val data = root.getJSONObject("data")
        val ed = sp.edit()
        var n = 0
        data.keys().forEach { k ->
            val o = data.optJSONObject(k) ?: return@forEach
            when (o.optString("t")) {
                "s" -> ed.putString(k, o.optString("v"))
                "b" -> ed.putBoolean(k, o.optBoolean("v"))
                "i" -> ed.putInt(k, o.optInt("v"))
                "l" -> ed.putLong(k, o.optLong("v"))
                "f" -> ed.putFloat(k, o.optDouble("v").toFloat())
                "set" -> {
                    val arr = o.optJSONArray("v") ?: JSONArray()
                    ed.putStringSet(k, (0 until arr.length()).map { arr.optString(it) }.toSet())
                }
                else -> return@forEach
            }
            n++
        }
        ed.commit()
        resumeCacheKey = null
        resumeCache = null
        val profiles = profiles().size
        val favs = favorites().size
        Result.success("$n Einstellungen übernommen · $profiles Profil(e) · $favs Favoriten im aktuellen Profil")
    } catch (e: Exception) {
        Result.failure(e)
    }

    companion object {
        const val DEFAULT_LIVE = "EU | Germany"
        const val DEFAULT_MOVIES = "[DE]"
        const val DEFAULT_SERIES = "[GE]"
        const val DEFAULT_EPG = "https://epgshare01.online/epgshare01/epg_ripper_DE1.xml.gz"

        @Volatile private var resumeCacheKey: String? = null
        @Volatile private var resumeCache: MutableMap<String, Resume>? = null
    }
}
