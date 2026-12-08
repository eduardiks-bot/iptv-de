package com.iptvde.app

import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Detailseite eines Films: Cover, Beschreibung, Fortsetzen / Von vorne, Favorit. */
class DetailActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: XtreamApi
    private lateinit var entry: Entry
    private lateinit var btnPlay: TextView
    private lateinit var btnRestart: TextView
    private lateinit var btnFav: TextView
    private lateinit var resumeBar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)
        prefs = Prefs(this)
        api = XtreamApi(prefs)
        entry = intent.getStringExtra(EXTRA_ENTRY)?.let { Entry.fromJson(JSONObject(it)) } ?: run { finish(); return }

        val backdrop = findViewById<ImageView>(R.id.backdrop)
        val poster = findViewById<ImageView>(R.id.poster)
        val title = findViewById<TextView>(R.id.title)
        val meta = findViewById<TextView>(R.id.meta)
        val plot = findViewById<TextView>(R.id.plot)
        val credits = findViewById<TextView>(R.id.credits)
        val loading = findViewById<ProgressBar>(R.id.loading)
        btnPlay = findViewById(R.id.btnPlay)
        btnRestart = findViewById(R.id.btnRestart)
        btnFav = findViewById(R.id.btnFav)
        resumeBar = findViewById(R.id.resumeBar)

        title.text = entry.name
        if (!entry.icon.isNullOrBlank()) {
            poster.load(entry.icon) { crossfade(true); placeholder(R.drawable.placeholder); error(R.drawable.placeholder) }
            backdrop.load(entry.icon)
        }

        btnPlay.setOnClickListener { Playback.playMovie(this, api, prefs, entry) }
        btnRestart.setOnClickListener { Playback.playMovie(this, api, prefs, entry, fromStart = true) }
        btnFav.setOnClickListener {
            prefs.toggleFavorite(entry)
            updateButtons()
        }
        listOf(btnPlay, btnRestart, btnFav).forEach { it.focusZoom(1.05f) }
        btnPlay.requestFocus()

        loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            val d = runCatching { api.vodInfo(entry.id) }.getOrNull()
            loading.visibility = View.GONE
            if (d == null) {
                plot.text = "Keine weiteren Infos vom Anbieter."
                return@launch
            }
            d.title?.let { if (it.isNotBlank()) title.text = it }
            meta.text = listOfNotNull(d.year, d.genre, d.duration, d.rating?.let { "★ $it" }).joinToString("  ·  ")
            meta.visibility = if (meta.text.isNullOrBlank()) View.GONE else View.VISIBLE
            plot.text = d.plot ?: "Keine Beschreibung vorhanden."
            credits.text = listOfNotNull(
                d.director?.let { "Regie: $it" },
                d.cast?.let { "Mit: $it" }
            ).joinToString("\n")
            credits.visibility = if (credits.text.isNullOrBlank()) View.GONE else View.VISIBLE
            (d.poster ?: entry.icon)?.let { poster.load(it) { crossfade(true); error(R.drawable.placeholder) } }
            (d.backdrop ?: d.poster)?.let { backdrop.load(it) { crossfade(true) } }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::btnPlay.isInitialized) updateButtons()
    }

    private fun updateButtons() {
        val r = prefs.resumeFor(entry)
        val canResume = r != null && !r.done && r.pos > 0
        btnPlay.text = if (canResume) "⏯ Fortsetzen (${Playback.formatPos(r!!.pos)})" else if (r?.done == true) "▶ Nochmal ansehen" else "▶ Abspielen"
        btnRestart.visibility = if (canResume) View.VISIBLE else View.GONE
        resumeBar.visibility = if (canResume) View.VISIBLE else View.GONE
        resumeBar.progress = r?.percent ?: 0
        btnFav.text = if (prefs.isFavorite(entry)) "★ Favorit" else "☆ Favorit"
    }

    companion object {
        const val EXTRA_ENTRY = "entry"
    }
}
