package com.iptvde.app

import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch
import org.json.JSONObject

class SeriesActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: XtreamApi
    private lateinit var series: Entry
    private lateinit var seasonAdapter: CategoryAdapter
    private lateinit var episodeAdapter: EntryAdapter
    private lateinit var status: TextView
    private lateinit var btnContinue: TextView
    private lateinit var btnFav: TextView
    private var seasons: Map<Int, List<Entry>> = emptyMap()
    private var allEpisodes: List<Entry> = emptyList()
    private var currentSeason = 0
    private var cover: String? = null
    private var seriesName = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_series)
        prefs = Prefs(this)
        api = XtreamApi(prefs)

        series = intent.getStringExtra(EXTRA_ENTRY)?.let { Entry.fromJson(JSONObject(it)) } ?: run { finish(); return }
        val playEpisode = if (savedInstanceState == null) intent.getStringExtra(EXTRA_PLAY_EPISODE) else null
        seriesName = series.name
        cover = series.icon

        val titleView = findViewById<TextView>(R.id.title)
        val meta = findViewById<TextView>(R.id.meta)
        val plot = findViewById<TextView>(R.id.plot)
        val poster = findViewById<ImageView>(R.id.poster)
        status = findViewById(R.id.status)
        btnContinue = findViewById(R.id.btnContinue)
        btnFav = findViewById(R.id.btnFav)
        val progress = findViewById<ProgressBar>(R.id.progress)

        titleView.text = seriesName
        cover?.let { poster.load(it) { crossfade(true); placeholder(R.drawable.placeholder); error(R.drawable.placeholder) } }

        btnFav.setOnClickListener { prefs.toggleFavorite(series); updateButtons() }
        btnContinue.setOnClickListener { continueWatching() }
        btnContinue.focusZoom(1.05f)
        btnFav.focusZoom(1.05f)

        val seasonList = findViewById<RecyclerView>(R.id.seasonList)
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        seasonList.layoutManager = LinearLayoutManager(
            this, if (portrait) RecyclerView.HORIZONTAL else RecyclerView.VERTICAL, false
        )
        seasonAdapter = CategoryAdapter(onClick = { c ->
            seasonAdapter.select(c.id)
            showSeason(c.id.toInt())
        })
        seasonList.adapter = seasonAdapter

        val episodeList = findViewById<RecyclerView>(R.id.episodeList)
        episodeList.layoutManager = GridLayoutManager(this, 2)
        episodeList.post {
            val dp = resources.displayMetrics.density
            (episodeList.layoutManager as GridLayoutManager).spanCount =
                (episodeList.width / (210 * dp)).toInt().coerceAtLeast(1)
        }
        episodeAdapter = EntryAdapter(prefs, { e, _ -> playFrom(e) }, ::episodeMenu, { Playback.tileInfo(prefs, it) })
        episodeList.adapter = episodeAdapter

        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val info = api.seriesInfo(series.id)
                seasons = info.seasons
                allEpisodes = seasons.values.flatten()
                val d = info.details
                d.title?.takeIf { it.isNotBlank() }?.let { seriesName = it; titleView.text = it }
                meta.text = listOfNotNull(d.year, d.genre, d.rating?.let { "★ $it" }, "${seasons.size} Staffeln").joinToString("  ·  ")
                plot.text = d.plot.orEmpty()
                plot.visibility = if (d.plot.isNullOrBlank()) View.GONE else View.VISIBLE
                if (cover.isNullOrBlank()) {
                    cover = d.poster
                    cover?.let { poster.load(it) { crossfade(true) } }
                }

                if (seasons.isEmpty()) {
                    status.text = "Keine Folgen gefunden."
                } else {
                    // Staffel des zuletzt gesehenen Fortschritts vorauswählen
                    val start = nextToWatch()?.first?.categoryId?.toIntOrNull() ?: seasons.keys.first()
                    val cats = seasons.keys.map { Category(it.toString(), "Staffel $it") }
                    seasonAdapter.submit(cats, start.toString())
                    showSeason(start)
                    updateButtons()
                    btnContinue.requestFocus()
                    if (playEpisode != null) {
                        allEpisodes.firstOrNull { it.id == playEpisode }?.let { playFrom(it) }
                    }
                }
            } catch (e: Exception) {
                status.text = "Fehler beim Laden: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::episodeAdapter.isInitialized && allEpisodes.isNotEmpty()) {
            episodeAdapter.notifyDataSetChanged()
            updateButtons()
        }
    }

    private fun showSeason(season: Int) {
        currentSeason = season
        val eps = seasons[season].orEmpty()
        episodeAdapter.submit(eps)
        status.text = "Staffel $season · ${eps.size} Folgen · lange drücken für Optionen"
    }

    /**
     * Welche Folge ist als Nächstes dran?
     * Zuletzt angefangene Folge (fortsetzen) oder die Folge nach der zuletzt fertig gesehenen.
     * @return Folge + ob fortgesetzt wird
     */
    private fun nextToWatch(): Pair<Entry, Boolean>? {
        if (allEpisodes.isEmpty()) return null
        val keys = allEpisodes.map { it.key }.toSet()
        val last = prefs.allResume().filter { it.entry.key in keys }.maxByOrNull { it.time } ?: return Pair(allEpisodes.first(), false)
        val idx = allEpisodes.indexOfFirst { it.key == last.entry.key }
        if (idx < 0) return Pair(allEpisodes.first(), false)
        return if (!last.done && last.pos > 0) Pair(allEpisodes[idx], true)
        else allEpisodes.getOrNull(idx + 1)?.let { Pair(it, false) }
    }

    private fun updateButtons() {
        btnFav.text = if (prefs.isFavorite(series)) "★ Favorit" else "☆ Favorit"
        val next = nextToWatch()
        btnContinue.visibility = if (allEpisodes.isEmpty()) View.GONE else View.VISIBLE
        btnContinue.text = when {
            next == null -> "✓ Alles gesehen – von vorne"
            next.second -> "⏯ Weiter: S${next.first.categoryId} · ${next.first.name.substringBefore(" · ")}"
            next.first == allEpisodes.first() && prefs.resumeFor(next.first) == null -> "▶ Ab Folge 1 ansehen"
            else -> "▶ Nächste: S${next.first.categoryId} · ${next.first.name.substringBefore(" · ")}"
        }
    }

    private fun continueWatching() {
        val next = nextToWatch()
        if (next == null) {
            allEpisodes.firstOrNull()?.let { playFrom(it, fromStart = true) }
        } else {
            playFrom(next.first)
        }
    }

    /** Ab dieser Folge abspielen – danach automatisch weiter, auch in die nächste Staffel. */
    private fun playFrom(e: Entry, fromStart: Boolean = false) {
        val idx = allEpisodes.indexOfFirst { it.key == e.key }
        if (idx < 0) return
        Playback.playEpisodes(this, api, prefs, allEpisodes, idx, seriesName, cover, fromStart)
    }

    private fun episodeMenu(e: Entry) {
        val r = prefs.resumeFor(e)
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        if (r != null && !r.done && r.pos > 0) {
            acts += "⏯ Fortsetzen (${Playback.formatPos(r.pos)})" to { playFrom(e) }
            acts += "↺ Von vorne" to { playFrom(e, fromStart = true) }
        } else {
            acts += "▶ Abspielen" to { playFrom(e, fromStart = true) }
        }
        acts += if (r?.done == true) "○ Als ungesehen markieren" to { prefs.setWatched(e, false); refresh() }
        else "✓ Als gesehen markieren" to { prefs.setWatched(e, true); refresh() }
        acts += "✓ Staffel $currentSeason bis hier als gesehen markieren" to {
            seasons[currentSeason].orEmpty().takeWhile { it.key != e.key }.forEach { prefs.setWatched(it, true) }
            prefs.setWatched(e, true)
            refresh()
        }
        AlertDialog.Builder(this)
            .setTitle(e.name)
            .setItems(acts.map { it.first }.toTypedArray()) { _, w -> acts[w].second() }
            .show()
    }

    private fun refresh() {
        episodeAdapter.notifyDataSetChanged()
        updateButtons()
    }

    companion object {
        const val EXTRA_ENTRY = "series_entry"
        const val EXTRA_PLAY_EPISODE = "play_episode"
    }
}
