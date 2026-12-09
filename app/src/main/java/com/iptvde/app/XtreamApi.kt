package com.iptvde.app

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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
        Net.getText(url)
    }

    private fun parseArray(text: String): JSONArray {
        val t = text.trim()
        return if (t.startsWith("[")) JSONArray(t) else JSONArray()
    }

    private fun JSONObject.str(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").ifBlank { null }
    }

    /** Prüft die Zugangsdaten und merkt sich Zeitzone und erlaubte Verbindungen des Servers. */
    suspend fun login(): Boolean {
        val o = JSONObject(get(null))
        val ui = o.optJSONObject("user_info") ?: return false
        val ok = ui.optInt("auth", 0) == 1
        if (ok) {
            ui.optString("max_connections").toIntOrNull()?.let { if (it > 0) prefs.maxConn = it }
            o.optJSONObject("server_info")?.optString("timezone")?.takeIf { it.isNotBlank() }?.let {
                prefs.serverTz = it
            }
        }
        return ok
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
                Section.LIVE -> {
                    val hasArchive = o.optString("tv_archive") == "1"
                    val days = o.optString("tv_archive_duration").toIntOrNull() ?: 0
                    Entry(
                        EntryType.LIVE, o.str("stream_id") ?: return@mapNotNull null,
                        o.str("name") ?: "?", o.str("stream_icon"), categoryId, null,
                        archiveDays = if (hasArchive) days.coerceAtLeast(1) else 0,
                        epgId = o.str("epg_channel_id")
                    )
                }
                Section.MOVIES -> {
                    val name = o.str("name") ?: "?"
                    Entry(
                        EntryType.MOVIE, o.str("stream_id") ?: return@mapNotNull null,
                        name, o.str("stream_icon"), categoryId,
                        o.str("container_extension"),
                        added = (o.optString("added").toLongOrNull() ?: 0L) * 1000,
                        year = yearOf(o, name),
                        rating = ratingOf(o),
                        genre = o.str("genre")
                    )
                }
                else -> {
                    val name = o.str("name") ?: "?"
                    Entry(
                        EntryType.SERIES, o.str("series_id") ?: return@mapNotNull null,
                        name, o.str("cover"), categoryId, null,
                        added = (o.optString("last_modified").toLongOrNull() ?: 0L) * 1000,
                        year = yearOf(o, name),
                        rating = ratingOf(o),
                        genre = o.str("genre")
                    )
                }
            }
        }
    }

    /** Jahr aus den Feldern des Anbieters oder aus dem Namen ("Avatar (2009)"). */
    private fun yearOf(o: JSONObject, name: String): Int {
        val fromField = listOf("year", "releaseDate", "release_date", "releasedate")
            .firstNotNullOfOrNull { k -> o.str(k)?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 } }
        if (fromField != null) return fromField
        val m = Regex("(?:\\(|\\[|\\s-\\s|\\s)((?:19|20)\\d{2})(?:\\)|\\]|\\s*$)").findAll(name).lastOrNull()
        val maxYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 1
        return m?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it <= maxYear } ?: 0  // "Blade Runner 2049" ist kein Jahr
    }

    /** Bewertung 0–10 */
    private fun ratingOf(o: JSONObject): Double {
        val r = o.optString("rating").replace(',', '.').toDoubleOrNull() ?: 0.0
        if (r > 0) return r.coerceAtMost(10.0)
        val r5 = o.optString("rating_5based").replace(',', '.').toDoubleOrNull() ?: 0.0
        return (r5 * 2).coerceAtMost(10.0)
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

    /** Infos zu Film oder Serie für die Detailseite. */
    data class Details(
        val title: String?, val plot: String?, val genre: String?, val year: String?,
        val duration: String?, val rating: String?, val cast: String?, val director: String?,
        val poster: String?, val backdrop: String?
    )

    class SeriesInfo(val details: Details, val seasons: Map<Int, List<Entry>>)

    private fun details(info: JSONObject?): Details {
        if (info == null) return Details(null, null, null, null, null, null, null, null, null, null)
        fun first(vararg keys: String): String? = keys.firstNotNullOfOrNull { k -> info.str(k) }
        val backdrop = when (val b = info.opt("backdrop_path")) {
            is JSONArray -> (0 until b.length()).map { b.optString(it) }.firstOrNull { it.isNotBlank() }
            is String -> b.ifBlank { null }
            else -> null
        }
        val year = first("releasedate", "releaseDate", "release_date", "year")?.take(4)
        val durRaw = first("duration")
        val duration = durRaw?.let { d ->
            val parts = d.split(":").mapNotNull { it.toIntOrNull() }
            if (parts.size >= 2) {
                val h = parts[0]; val m = parts[1]
                if (h > 0) "$h Std $m Min" else "$m Min"
            } else d
        } ?: first("episode_run_time")?.let { "$it Min" }
        val rating = first("rating", "rating_5based")?.toDoubleOrNull()?.takeIf { it > 0 }?.let {
            String.format(java.util.Locale.GERMANY, "%.1f", it)
        }
        return Details(
            first("name", "title", "o_name"), first("plot", "description"), first("genre"), year,
            duration, rating, first("cast", "actors"), first("director"),
            first("movie_image", "cover", "cover_big"), backdrop
        )
    }

    suspend fun vodInfo(vodId: String): Details {
        val text = get("get_vod_info", "&vod_id=${enc(vodId)}").trim()
        if (!text.startsWith("{")) return details(null)
        return details(JSONObject(text).optJSONObject("info"))
    }

    /** Serieninfos und Staffelnummer -> Folgen */
    suspend fun seriesInfo(seriesId: String): SeriesInfo {
        val o = JSONObject(get("get_series_info", "&series_id=${enc(seriesId)}"))
        val result = sortedMapOf<Int, MutableList<Entry>>()
        val order = HashMap<String, Int>()

        fun addEpisode(seasonFallback: Int, e: JSONObject) {
            val id = e.str("id") ?: return
            val season = e.optString("season").toIntOrNull() ?: seasonFallback
            val num = e.optString("episode_num").toIntOrNull()
            val title = e.str("title") ?: "Folge"
            val name = if (num != null) "Folge $num · $title" else title
            val img = e.optJSONObject("info")?.str("movie_image")
            order[id] = num ?: 0
            result.getOrPut(season) { mutableListOf() }.add(
                Entry(EntryType.EPISODE, id, name, img, season.toString(), e.str("container_extension"), seriesId = seriesId)
            )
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
        result.values.forEach { list -> list.sortBy { order[it.id] ?: 0 } }
        return SeriesInfo(details(o.optJSONObject("info")), result)
    }

    /** Programm des Anbieters für einen Sender (mit Archiv-Kennzeichen). Ersatz, wenn das externe EPG nichts hat. */
    suspend fun providerEpg(streamId: String): List<Epg.Programme> {
        val text = get("get_simple_data_table", "&stream_id=${enc(streamId)}").trim()
        if (!text.startsWith("{")) return emptyList()
        val arr = JSONObject(text).optJSONArray("epg_listings") ?: return emptyList()
        fun b64(s: String?): String {
            if (s.isNullOrBlank()) return ""
            return try {
                String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
            } catch (e: Exception) {
                s
            }
        }
        return (0 until arr.length()).mapNotNull {
            val p = arr.optJSONObject(it) ?: return@mapNotNull null
            val start = p.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val stop = p.optString("stop_timestamp").toLongOrNull() ?: return@mapNotNull null
            Epg.Programme(
                start * 1000, stop * 1000, b64(p.str("title")).ifBlank { "Sendung" },
                b64(p.str("description")).ifBlank { null },
                archive = p.optString("has_archive") == "1"
            )
        }.sortedBy { it.start }
    }

    /** Ergebnis einer Senderprüfung */
    enum class Probe { OK, DEAD, UNKNOWN }

    /**
     * Testet, ob ein Sender wirklich Daten liefert.
     * Nur eindeutige Fälle gelten als "tot" (404/410 oder Stream ohne Daten).
     * Belegte Verbindung, Sperre oder Zeitüberschreitung = UNKNOWN (Sender wird NICHT ausgeblendet).
     */
    suspend fun probe(url: String): Probe = withContext(Dispatchers.IO) {
        val first = probeOnce(url)
        if (first == Probe.OK) return@withContext Probe.OK
        delay(800)
        val second = probeOnce(url)
        when {
            second == Probe.OK -> Probe.OK
            first == Probe.DEAD && second == Probe.DEAD -> Probe.DEAD
            else -> Probe.UNKNOWN
        }
    }

    private fun probeOnce(url: String): Probe {
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = Net.open(url, connectTimeout = 7_000, readTimeout = 7_000)
            val code = conn.responseCode
            when {
                code == 404 || code == 410 -> return Probe.DEAD
                code !in 200..299 -> return Probe.UNKNOWN // 401/403/429/5xx: meist "Verbindung belegt" oder Sperre
            }
            val buf = ByteArray(4096)
            var total = 0
            var ended = false
            conn.inputStream.use { input ->
                while (total < buf.size) {
                    val n = input.read(buf, total, buf.size - total)
                    if (n <= 0) { ended = true; break }
                    total += n
                }
            }
            val ok = if (url.endsWith(".m3u8")) String(buf, 0, total).contains("#EXTM3U") else total >= 376
            when {
                ok -> Probe.OK
                ended -> Probe.DEAD      // Server hat sauber "nichts" geliefert
                else -> Probe.UNKNOWN
            }
        } catch (e: java.net.SocketTimeoutException) {
            Probe.UNKNOWN
        } catch (e: Exception) {
            Probe.UNKNOWN
        } finally {
            conn?.disconnect()
        }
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

    /** Adresse einer vergangenen Sendung aus dem Archiv (Xtream-Timeshift). */
    fun archiveUrl(e: Entry, startMillis: Long, stopMillis: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(prefs.serverTz)
        }
        val minutes = ((stopMillis - startMillis) / 60_000L).toInt().coerceAtLeast(1) + 5
        return "${prefs.server}/timeshift/$u/$p/$minutes/${fmt.format(Date(startMillis))}/${e.id}.ts"
    }

    companion object {
        const val USER_AGENT = Net.USER_AGENT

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
