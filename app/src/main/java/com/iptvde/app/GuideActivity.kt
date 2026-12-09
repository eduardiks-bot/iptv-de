package com.iptvde.app

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch

/**
 * TV-Guide: Sender untereinander, Zeit waagerecht.
 * Mit ◀ / ▶ (oder Links am ersten / Rechts am letzten Feld) wird das Zeitfenster verschoben.
 */
class GuideActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: XtreamApi
    private lateinit var adapter: GuideAdapter
    private lateinit var list: RecyclerView
    private lateinit var timeHeader: LinearLayout
    private lateinit var status: TextView
    private lateinit var dayLabel: TextView
    private lateinit var catAdapter: CategoryAdapter

    private var processed: Repo.SectionData? = null
    private var category = FAV
    private var windowStart = 0L
    private var windowMinutes = 150

    private val epgListener: () -> Unit = { if (::adapter.isInitialized) { adapter.notifyDataSetChanged(); showStatus() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guide)
        prefs = Prefs(this)
        api = XtreamApi(prefs)

        list = findViewById(R.id.guideList)
        timeHeader = findViewById(R.id.timeHeader)
        status = findViewById(R.id.status)
        dayLabel = findViewById(R.id.dayLabel)
        val progress = findViewById<ProgressBar>(R.id.progress)

        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        windowMinutes = if (portrait) 90 else 150
        val channelWidth = if (portrait) 96 else 170
        findViewById<View>(R.id.headerSpacer).layoutParams.width = (channelWidth * resources.displayMetrics.density).toInt()

        findViewById<View>(R.id.btnPrev).setOnClickListener { shift(-60) }
        findViewById<View>(R.id.btnNext).setOnClickListener { shift(+60) }
        findViewById<View>(R.id.btnNow).setOnClickListener { resetWindow(); render() }
        listOf(R.id.btnPrev, R.id.btnNext, R.id.btnNow).forEach { findViewById<View>(it).focusZoom(1.05f) }

        val cats = findViewById<RecyclerView>(R.id.guideCategories)
        cats.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        catAdapter = CategoryAdapter(onClick = { c ->
            category = c.id
            catAdapter.select(c.id)
            render()
            list.scrollToPosition(0)
        })
        cats.adapter = catAdapter

        list.layoutManager = LinearLayoutManager(this)
        adapter = GuideAdapter(channelWidth, ::onBlock, ::onBlockLong, ::onChannel, ::onEdge)
        list.adapter = adapter

        resetWindow()
        Epg.addListener(epgListener)

        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val raw = Repo.load(applicationContext, api, prefs, Section.LIVE)
                processed = Channels.process(raw, prefs)
                val favLive = prefs.favorites().any { it.type == EntryType.LIVE }
                category = if (favLive) FAV else ALL
                val chips = listOf(Category(FAV, "★ Favoriten"), Category(ALL, "Alle")) + processed!!.categories
                catAdapter.submit(chips, category)
                render()
                Epg.load(applicationContext, prefs, raw.entries)
            } catch (e: Exception) {
                status.text = "Fehler beim Laden: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    override fun onDestroy() {
        Epg.removeListener(epgListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    private fun resetWindow() {
        val now = System.currentTimeMillis()
        val half = 30L * 60 * 1000
        windowStart = (now / half) * half - half
    }

    private fun shift(minutes: Int) {
        windowStart += minutes * 60_000L
        render()
    }

    private fun currentChannels(): List<Entry> {
        val d = processed ?: return emptyList()
        val all = d.entries.distinctBy { it.id }
        return when (category) {
            FAV -> {
                val favs = prefs.favorites().filter { it.type == EntryType.LIVE }
                // aktuelle Daten (Archiv etc.) bevorzugen, Reihenfolge der Favoriten behalten
                favs.map { f -> all.firstOrNull { it.id == f.id } ?: f }
            }
            ALL -> all
            else -> d.entries.filter { it.categoryId == category }.distinctBy { it.id }
        }
    }

    private fun render() {
        val ws = windowStart
        val we = ws + windowMinutes * 60_000L
        adapter.setWindow(ws, we)
        adapter.submit(currentChannels())

        // Zeitleiste
        timeHeader.removeAllViews()
        var t = ws
        while (t < we) {
            val tv = TextView(this).apply {
                text = EpgActivity.hm(t)
                setTextColor(ContextCompat.getColor(this@GuideActivity, R.color.text_dim))
                textSize = 13f
                setPadding((6 * resources.displayMetrics.density).toInt(), 0, 0, 0)
            }
            timeHeader.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 30f))
            t += 30 * 60_000L
        }
        dayLabel.text = java.text.SimpleDateFormat("EEEE, dd.MM.", java.util.Locale.GERMANY).format(java.util.Date(ws))
        showStatus()
    }

    private fun showStatus() {
        val n = adapter.itemCount
        status.text = when {
            processed == null -> "Lade Sender …"
            n == 0 && category == FAV -> "Keine Lieblingssender. Oben „Alle“ wählen oder Sender als Favorit markieren."
            else -> "$n Sender · ${Epg.status} · OK = ansehen, lange OK = Programm & Archiv"
        }
    }

    private fun onBlock(row: Int, e: Entry, p: Epg.Programme?) {
        val channels = adapter.items
        val playLive = { Playback.playLive(this, api, channels, row) }
        if (p == null) playLive() else Playback.onProgramme(this, api, e, p, playLive)
    }

    private fun onBlockLong(e: Entry) {
        startActivity(Intent(this, EpgActivity::class.java).putExtra(EpgActivity.EXTRA_ENTRY, e.toJson().toString()))
    }

    private fun onChannel(row: Int) = Playback.playLive(this, api, adapter.items, row)

    /** Links am ersten bzw. rechts am letzten Feld: Zeitfenster verschieben, Fokus in der Zeile halten. */
    private fun onEdge(row: Int, dir: Int) {
        shift(dir * 60)
        list.post {
            val vh = list.findViewHolderForAdapterPosition(row) as? GuideAdapter.VH ?: return@post
            val blocks = vh.blocks
            (if (dir > 0) blocks.firstOrNull() else blocks.lastOrNull())?.requestFocus()
        }
    }

    companion object {
        private const val FAV = "__fav__"
        private const val ALL = "__all__"
    }
}

class GuideAdapter(
    private val channelWidthDp: Int,
    private val onBlock: (Int, Entry, Epg.Programme?) -> Unit,
    private val onBlockLong: (Entry) -> Unit,
    private val onChannel: (Int) -> Unit,
    private val onEdge: (Int, Int) -> Unit
) : RecyclerView.Adapter<GuideAdapter.VH>() {

    var items: List<Entry> = emptyList()
        private set
    private var ws = 0L
    private var we = 0L

    fun setWindow(start: Long, end: Long) {
        ws = start; we = end
    }

    fun submit(list: List<Entry>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val channel: View = v.findViewById(R.id.channelCell)
        val logo: ImageView = v.findViewById(R.id.logo)
        val name: TextView = v.findViewById(R.id.name)
        val programmes: LinearLayout = v.findViewById(R.id.programmes)
        val blocks = mutableListOf<View>()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_guide_row, parent, false)
        val vh = VH(v)
        vh.channel.layoutParams.width = (channelWidthDp * parent.resources.displayMetrics.density).toInt()
        // Senderfeld nur per Touch; mit der Fernbedienung bleibt der Fokus in den Sendungen
        vh.channel.isFocusable = false
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val e = items[position]
        val ctx = h.itemView.context
        h.name.text = "${position + 1}  ${e.name}"
        if (e.icon.isNullOrBlank()) h.logo.setImageResource(R.drawable.placeholder)
        else h.logo.load(e.icon) { placeholder(R.drawable.placeholder); error(R.drawable.placeholder) }
        h.channel.setOnClickListener { onChannel(h.bindingAdapterPosition) }
        h.channel.setOnLongClickListener { onBlockLong(e); true }

        h.programmes.removeAllViews()
        h.blocks.clear()
        val now = System.currentTimeMillis()
        val progs = Epg.programmes(e).filter { it.stop > ws && it.start < we }
        val d = ctx.resources.displayMetrics.density

        fun gap(ms: Long) {
            if (ms <= 0) return
            h.programmes.addView(View(ctx), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, ms / 60_000f))
        }

        fun block(p: Epg.Programme?, ms: Long) {
            val tv = TextView(ctx).apply {
                val title = p?.title ?: "Keine Programmdaten – OK = live ansehen"
                val sb = SpannableStringBuilder(title)
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (p != null) sb.append("\n").append(EpgActivity.hm(p.start)).append(" – ").append(EpgActivity.hm(p.stop))
                text = sb
                textSize = 12.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(ContextCompat.getColor(ctx, R.color.text))
                setPadding((8 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_focus)
                isFocusable = true
                isClickable = true
                isSelected = p != null && p.start <= now && p.stop > now
                alpha = if (p != null && p.stop <= now && !Playback.canPlayArchive(e, p, now)) 0.5f else 1f
                setOnClickListener { onBlock(h.bindingAdapterPosition, e, p) }
                setOnLongClickListener { onBlockLong(e); true }
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, ms / 60_000f)
            lp.setMargins((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
            h.programmes.addView(tv, lp)
            h.blocks += tv
        }

        if (progs.isEmpty()) {
            block(null, we - ws)
        } else {
            var cursor = ws
            for (p in progs) {
                val s = maxOf(p.start, ws, cursor)
                val en = minOf(p.stop, we)
                if (en <= s) continue
                gap(s - cursor)
                block(p, en - s)
                cursor = en
            }
            gap(we - cursor)
        }

        // Am Rand links/rechts das Zeitfenster verschieben
        h.blocks.forEachIndexed { i, b ->
            b.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when {
                    keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && i == h.blocks.lastIndex -> {
                        onEdge(h.bindingAdapterPosition, +1); true
                    }
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT && i == 0 -> {
                        onEdge(h.bindingAdapterPosition, -1); true
                    }
                    else -> false
                }
            }
        }
    }

    override fun getItemCount() = items.size
}
