package com.iptvde.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

class SeriesActivity : AppCompatActivity() {

    private lateinit var api: XtreamApi
    private lateinit var seasonAdapter: CategoryAdapter
    private lateinit var episodeAdapter: EntryAdapter
    private lateinit var status: TextView
    private var seasons: Map<Int, List<Entry>> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_series)
        val prefs = Prefs(this)
        api = XtreamApi(prefs)

        val id = intent.getStringExtra(EXTRA_ID) ?: run { finish(); return }
        findViewById<TextView>(R.id.title).text = intent.getStringExtra(EXTRA_NAME) ?: ""
        status = findViewById(R.id.status)
        val progress = findViewById<ProgressBar>(R.id.progress)

        val seasonList = findViewById<RecyclerView>(R.id.seasonList)
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        seasonList.layoutManager = LinearLayoutManager(
            this, if (portrait) RecyclerView.HORIZONTAL else RecyclerView.VERTICAL, false
        )
        seasonAdapter = CategoryAdapter { c ->
            seasonAdapter.select(c.id)
            showSeason(c.id.toInt())
        }
        seasonList.adapter = seasonAdapter

        val episodeList = findViewById<RecyclerView>(R.id.episodeList)
        episodeList.layoutManager = GridLayoutManager(this, 2)
        episodeList.post {
            val dp = resources.displayMetrics.density
            (episodeList.layoutManager as GridLayoutManager).spanCount =
                (episodeList.width / (220 * dp)).toInt().coerceAtLeast(1)
        }
        episodeAdapter = EntryAdapter(prefs, { _, pos -> play(pos) })
        episodeList.adapter = episodeAdapter

        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                seasons = api.seriesInfo(id)
                if (seasons.isEmpty()) {
                    status.text = "Keine Folgen gefunden."
                } else {
                    val cats = seasons.keys.map { Category(it.toString(), "Staffel $it") }
                    seasonAdapter.submit(cats, cats.first().id)
                    showSeason(seasons.keys.first())
                    seasonList.requestFocus()
                }
            } catch (e: Exception) {
                status.text = "Fehler beim Laden: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    private fun showSeason(season: Int) {
        val eps = seasons[season].orEmpty()
        episodeAdapter.submit(eps)
        status.text = "${eps.size} Folgen"
    }

    /** Ganze Staffel ab der gewählten Folge abspielen – nächste Folge startet automatisch. */
    private fun play(position: Int) {
        val eps = episodeAdapter.items
        if (position !in eps.indices) return
        PlayerQueue.set(eps.map { PlayItem(it.name, api.urlFor(it)) }, position, isLive = false)
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    companion object {
        const val EXTRA_ID = "series_id"
        const val EXTRA_NAME = "series_name"
    }
}
