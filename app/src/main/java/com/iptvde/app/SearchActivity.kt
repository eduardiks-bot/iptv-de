package com.iptvde.app

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

/** Suche über Sender, Filme, Serien und Sendungstitel im TV-Programm. */
class SearchActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: XtreamApi
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var adapter: SearchAdapter

    private var lives: List<Entry> = emptyList()
    private var movies: List<Entry> = emptyList()
    private var series: List<Entry> = emptyList()
    private var loading = true

    private val handler = Handler(Looper.getMainLooper())
    private val runSearch = Runnable { search() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        prefs = Prefs(this)
        api = XtreamApi(prefs)
        input = findViewById(R.id.query)
        status = findViewById(R.id.status)
        val progress = findViewById<ProgressBar>(R.id.progress)

        val list = findViewById<RecyclerView>(R.id.results)
        list.layoutManager = LinearLayoutManager(this)
        adapter = SearchAdapter(prefs, ::openEntry, ::openProgramme)
        list.adapter = adapter

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                handler.removeCallbacks(runSearch)
                handler.postDelayed(runSearch, 450)
            }
        })
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                handler.removeCallbacks(runSearch); search(); true
            } else false
        }
        input.requestFocus()

        // Alle Listen laden (meist schon zwischengespeichert)
        progress.visibility = View.VISIBLE
        status.text = "Listen werden geladen …"
        lifecycleScope.launch {
            try {
                val raw = runCatching { Repo.load(applicationContext, api, prefs, Section.LIVE) }.getOrNull()
                raw?.let {
                    lives = Channels.process(it, prefs).entries.distinctBy { e -> e.id }
                    Epg.load(applicationContext, prefs, it.entries)
                }
                movies = runCatching { Repo.load(applicationContext, api, prefs, Section.MOVIES) }.getOrNull()
                    ?.entries?.distinctBy { it.id }.orEmpty()
                series = runCatching { Repo.load(applicationContext, api, prefs, Section.SERIES) }.getOrNull()
                    ?.entries?.distinctBy { it.id }.orEmpty()
            } finally {
                loading = false
                progress.visibility = View.GONE
                search()
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) adapter.refreshTiles()
    }

    private fun search() {
        val q = input.text.toString().trim()
        if (q.length < 2) {
            adapter.submit(emptyList())
            status.text = if (loading) "Listen werden geladen …" else "Mindestens 2 Buchstaben eingeben – z. B. „Tatort“, „Sky Sport“ oder „Avatar“."
            return
        }
        val n = XtreamApi.norm(q)
        fun match(e: Entry) = XtreamApi.norm(e.name).contains(n)

        val items = mutableListOf<SearchItem>()
        val l = lives.filter(::match).take(60)
        val m = movies.filter(::match).sortedByDescending { it.added }.take(60)
        val s = series.filter(::match).sortedByDescending { it.added }.take(60)
        val p = Epg.search(q, lives)
        if (l.isNotEmpty()) items += SearchItem.Row("📺 Sender (${l.size})", l)
        if (m.isNotEmpty()) items += SearchItem.Row("🎬 Filme (${m.size})", m)
        if (s.isNotEmpty()) items += SearchItem.Row("🎞 Serien (${s.size})", s)
        if (p.isNotEmpty()) {
            items += SearchItem.Header("📅 Im TV-Programm (${p.size}) – kommende zuerst, dann Archiv")
            p.forEach { (e, prog) -> items += SearchItem.Prog(e, prog) }
        }
        adapter.submit(items)
        status.text = if (items.isEmpty()) "Nichts gefunden für „$q“." +
            (if (loading) " (Listen laden noch …)" else "")
        else "Ergebnisse für „$q“" + (if (loading) " (Listen laden noch …)" else "")
    }

    private fun openEntry(e: Entry, row: List<Entry>) {
        when (e.type) {
            EntryType.LIVE -> Playback.playLive(this, api, row, row.indexOfFirst { it.key == e.key }.coerceAtLeast(0))
            EntryType.MOVIE -> startActivity(Intent(this, DetailActivity::class.java)
                .putExtra(DetailActivity.EXTRA_ENTRY, e.toJson().toString()))
            EntryType.SERIES -> startActivity(Intent(this, SeriesActivity::class.java)
                .putExtra(SeriesActivity.EXTRA_ENTRY, e.toJson().toString()))
            EntryType.EPISODE -> {}
        }
    }

    private fun openProgramme(e: Entry, p: Epg.Programme) {
        Playback.onProgramme(this, api, e, p) { Playback.playLive(this, api, listOf(e), 0) }
    }
}

sealed class SearchItem {
    data class Header(val text: String) : SearchItem()
    data class Row(val title: String, val entries: List<Entry>) : SearchItem()
    data class Prog(val entry: Entry, val programme: Epg.Programme) : SearchItem()
}

class SearchAdapter(
    private val prefs: Prefs,
    private val onEntry: (Entry, List<Entry>) -> Unit,
    private val onProgramme: (Entry, Epg.Programme) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<SearchItem> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    fun submit(list: List<SearchItem>) {
        items = list
        notifyDataSetChanged()
    }

    fun refreshTiles() = notifyItemRangeChanged(0, itemCount, "tiles")

    class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        val text: TextView = v.findViewById(R.id.rowTitle)
    }

    inner class RowVH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val list: RecyclerView = v.findViewById(R.id.rowList)
        var entries: List<Entry> = emptyList()
        var adapter: EntryAdapter? = null
        var width = 0
    }

    class ProgVH(v: View) : RecyclerView.ViewHolder(v) {
        val time: TextView = v.findViewById(R.id.time)
        val title: TextView = v.findViewById(R.id.title)
        val desc: TextView = v.findViewById(R.id.desc)
        val badge: TextView = v.findViewById(R.id.badge)
    }

    override fun getItemViewType(position: Int) = when (items[position]) {
        is SearchItem.Header -> 0
        is SearchItem.Row -> 1
        is SearchItem.Prog -> 2
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return when (viewType) {
            0 -> {
                val v = inf.inflate(R.layout.item_home_row, parent, false)
                v.findViewById<View>(R.id.rowList).visibility = View.GONE
                HeaderVH(v)
            }
            1 -> RowVH(inf.inflate(R.layout.item_home_row, parent, false)).also {
                it.list.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
                it.list.setRecycledViewPool(pool)
            }
            else -> ProgVH(inf.inflate(R.layout.item_programme, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains("tiles") && holder is RowVH) holder.adapter?.notifyDataSetChanged()
        else super.onBindViewHolder(holder, position, payloads)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is SearchItem.Header -> (holder as HeaderVH).text.text = item.text
            is SearchItem.Row -> {
                val h = holder as RowVH
                h.title.text = item.title
                h.entries = item.entries
                val w = if (item.entries.firstOrNull()?.type == EntryType.LIVE) 180 else 135
                if (h.adapter == null || h.width != w) {
                    h.width = w
                    h.adapter = EntryAdapter(prefs, { e, _ -> onEntry(e, h.entries) }, null, { Playback.tileInfo(prefs, it) }, w)
                    h.list.adapter = h.adapter
                }
                h.adapter?.submit(item.entries)
            }
            is SearchItem.Prog -> {
                val h = holder as ProgVH
                val p = item.programme
                val e = item.entry
                val now = System.currentTimeMillis()
                h.time.text = "${EpgActivity.dayHm(p.start)} – ${EpgActivity.hm(p.stop)}  ·  ${e.name}"
                h.title.text = p.title
                h.desc.text = p.desc.orEmpty()
                h.desc.visibility = if (p.desc.isNullOrBlank()) View.GONE else View.VISIBLE
                val badge = when {
                    p.start <= now && p.stop > now -> "● LIVE"
                    p.stop <= now && Playback.canPlayArchive(e, p, now) -> "⏪ Archiv"
                    p.start > now -> "Demnächst"
                    else -> null
                }
                h.badge.text = badge.orEmpty()
                h.badge.visibility = if (badge == null) View.GONE else View.VISIBLE
                h.itemView.alpha = if (p.stop <= now && !Playback.canPlayArchive(e, p, now)) 0.55f else 1f
                h.itemView.setOnClickListener { onProgramme(e, p) }
                h.itemView.focusZoom(1.02f)
            }
        }
    }

    override fun getItemCount() = items.size
}
