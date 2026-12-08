package com.iptvde.app

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class XtreamApi(private val prefs: Prefs) {

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private suspend fun get(action: String?, extra: String = ""): String = withContext(Dispatchers.IO) {
        val url = buildString {
            append(prefs.server)
            append("/player_api.php?username=").append(enc(prefs.user))
            append("&password=").append(enc(prefs.pass))
            if (action != null) append("&action=").append(action)
            append(extra)
        }
        var conn = URL(url).openConnection() as HttpURLConnection
        var redirects = 0
        while (true) {
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            // Weiterleitungen zwischen http und https manuell folgen
            if (code in 301..308 && redirects < 5) {
                val loc = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                conn = URL(URL(url), loc).openConnection() as HttpURLConnection
                redirects++
                continue
            }
            break
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Server antwortet mit HTTP $code")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseArray(text: String): JSONArray {
        val t = text.trim()
        return if (t.startsWith("[")) JSONArray(t) else JSONArray()
    }

    private fun JSONObject.str(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").ifBlank { null }
    }

    suspend fun login(): Boolean {
        val o = JSONObject(get(null))
        val ui = o.optJSONObject("user_info") ?: return false
        return ui.optInt("auth", 0) == 1
    }

    private suspend fun categories(kind: String): List<Category> {
        val arr = parseArray(get("get_${kind}_categories"))
        return (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            val id = o.str("category_id") ?: return@mapNotNull null
            Category(id, o.str("category_name") ?: id)
        }
    }

    private suspend fun streams(section: Section, categoryId: String): List<Entry> {
        val action = when (section) {
            Section.LIVE -> "get_live_streams"
            Section.MOVIES -> "get_vod_streams"
            else -> "get_series"
        }
        val arr = parseArray(get(action, "&category_id=${enc(categoryId)}"))
        return (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            when (section) {
                Section.LIVE -> Entry(
                    EntryType.LIVE, o.str("stream_id") ?: return@mapNotNull null,
                    o.str("name") ?: "?", o.str("stream_icon"), categoryId, null
                )
                Section.MOVIES -> Entry(
                    EntryType.MOVIE, o.str("stream_id") ?: return@mapNotNull null,
                    o.str("name") ?: "?", o.str("stream_icon"), categoryId,
                    o.str("container_extension")
                )
                else -> Entry(
                    EntryType.SERIES, o.str("series_id") ?: return@mapNotNull null,
                    o.str("name") ?: "?", o.str("cover"), categoryId, null
                )
            }
        }
    }

    /**
     * Lädt nur die Kategorien, deren Name einen der Filterbegriffe enthält,
     * und danach nur deren Inhalte. So wird nie die komplette (riesige) Liste geladen.
     */
    suspend fun loadSection(section: Section, filter: String): Repo.SectionData = coroutineScope {
        val kind = when (section) {
            Section.LIVE -> "live"
            Section.MOVIES -> "vod"
            else -> "series"
        }
        val keywords = filter.split(",").map { norm(it) }.filter { it.isNotEmpty() }
        val cats = categories(kind).filter { c ->
            val n = norm(c.name)
            keywords.isEmpty() || keywords.any { n.contains(it) }
        }
        val limit = Semaphore(6)
        val lists = cats.map { c ->
            async { limit.withPermit { runCatching { streams(section, c.id) }.getOrDefault(emptyList()) } }
        }.awaitAll()
        Repo.SectionData(cats, lists.flatten())
    }

    /** Staffelnummer -> Folgen */
    suspend fun seriesInfo(seriesId: String): Map<Int, List<Entry>> {
        val o = JSONObject(get("get_series_info", "&series_id=${enc(seriesId)}"))
        val result = sortedMapOf<Int, MutableList<Entry>>()

        fun addEpisode(seasonFallback: Int, e: JSONObject) {
            val id = e.str("id") ?: return
            val season = e.optString("season").toIntOrNull() ?: seasonFallback
            val num = e.optString("episode_num").toIntOrNull()
            val title = e.str("title") ?: "Folge"
            val name = if (num != null) "Folge $num · $title" else title
            val img = e.optJSONObject("info")?.str("movie_image")
            result.getOrPut(season) { mutableListOf() }
                .add(Entry(EntryType.EPISODE, id, name, img, season.toString(), e.str("container_extension")))
        }

        when (val eps = o.opt("episodes")) {
            is JSONObject -> eps.keys().forEach { key ->
                val list = eps.optJSONArray(key) ?: return@forEach
                val s = key.toIntOrNull() ?: 0
                for (i in 0 until list.length()) list.optJSONObject(i)?.let { addEpisode(s, it) }
            }
            is JSONArray -> for (i in 0 until eps.length()) {
                when (val item = eps.opt(i)) {
                    is JSONArray -> for (j in 0 until item.length()) item.optJSONObject(j)?.let { addEpisode(i + 1, it) }
                    is JSONObject -> addEpisode(i + 1, item)
                }
            }
        }
        result.values.forEach { list ->
            list.sortBy { it.name.substringAfter("Folge ").substringBefore(" ").toIntOrNull() ?: 0 }
        }
        return result
    }

    // ---------- Stream-Adressen ----------

    private val u get() = Uri.encode(prefs.user)
    private val p get() = Uri.encode(prefs.pass)

    fun urlFor(e: Entry): String = when (e.type) {
        EntryType.LIVE -> "${prefs.server}/live/$u/$p/${e.id}.${if (prefs.liveHls) "m3u8" else "ts"}"
        EntryType.MOVIE -> "${prefs.server}/movie/$u/$p/${e.id}.${e.ext ?: "mp4"}"
        EntryType.EPISODE -> "${prefs.server}/series/$u/$p/${e.id}.${e.ext ?: "mp4"}"
        EntryType.SERIES -> ""
    }

    companion object {
        const val USER_AGENT = "IPTV-DE/1.0"

        /** Kleinschreibung, Leerzeichen entfernt: "EU|Germany" == "eu | germany" */
        fun norm(s: String) = s.lowercase().replace(Regex("\\s+"), "")

        /** Macht aus Eingaben wie "host:8080/" oder einem M3U-Link eine saubere Server-Adresse. */
        fun normalizeServer(input: String): String {
            var s = input.trim()
            if (s.isEmpty()) return s
            if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
            val uri = Uri.parse(s)
            val scheme = uri.scheme ?: "http"
            val auth = uri.encodedAuthority ?: return s.trimEnd('/')
            return "$scheme://$auth"
        }
    }
}

object Repo {
    class SectionData(val categories: List<Category>, val entries: List<Entry>)

    private val cache = mutableMapOf<Section, SectionData>()

    fun clear() = cache.clear()

    suspend fun load(api: XtreamApi, prefs: Prefs, section: Section, force: Boolean = false): SectionData {
        if (!force) cache[section]?.let { return it }
        val filter = when (section) {
            Section.LIVE -> prefs.liveFilter
            Section.MOVIES -> prefs.movieFilter
            else -> prefs.seriesFilter
        }
        return api.loadSection(section, filter).also { cache[section] = it }
    }
}
