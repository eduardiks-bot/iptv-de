package com.iptvde.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load

/** Leichtes Vergrößern beim Fokus (Fernbedienung). */
fun View.focusZoom(scale: Float = 1.06f) {
    setOnFocusChangeListener { v, has ->
        v.animate().scaleX(if (has) scale else 1f).scaleY(if (has) scale else 1f).setDuration(120).start()
    }
}

fun View.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

class CategoryAdapter(
    private val onClick: (Category) -> Unit,
    /** Fernseher: Kategorie schon beim Darüberfahren auswählen */
    private val onFocus: ((Category) -> Unit)? = null,
    /** Lange drücken (z. B. Kategorie ausblenden) */
    private val onLongClick: ((Category) -> Unit)? = null
) : RecyclerView.Adapter<CategoryAdapter.VH>() {

    private var items: List<Category> = emptyList()
    private var selectedId: String? = null

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.text)
    }

    fun submit(list: List<Category>, selected: String?) {
        items = list
        selectedId = selected
        notifyDataSetChanged()
    }

    fun select(id: String?) {
        selectedId = id
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_category, parent, false)
        val lm = (parent as? RecyclerView)?.layoutManager as? LinearLayoutManager
        v.layoutParams = v.layoutParams.apply {
            width = if (lm?.orientation == RecyclerView.HORIZONTAL) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT
        }
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        holder.text.text = c.name
        holder.itemView.isSelected = c.id == selectedId
        holder.itemView.setOnClickListener { onClick(c) }
        if (onLongClick != null) holder.itemView.setOnLongClickListener { onLongClick.invoke(c); true }
        if (onFocus != null) {
            holder.itemView.setOnFocusChangeListener { v, has ->
                v.animate().scaleX(if (has) 1.03f else 1f).scaleY(if (has) 1.03f else 1f).setDuration(120).start()
                if (has) onFocus.invoke(c)
            }
        } else {
            holder.itemView.focusZoom(1.03f)
        }
    }

    override fun getItemCount() = items.size
}

/**
 * Kacheln für Sender, Filme, Serien und Folgen.
 * @param info Zusatzzeile + Fortschrittsbalken (laufende Sendung, Wiedergabestand)
 * @param cardWidthDp feste Breite (für waagerechte Reihen), sonst Rasterbreite
 */
class EntryAdapter(
    private val prefs: Prefs,
    private val onClick: (Entry, Int) -> Unit,
    private val onLongClick: ((Entry) -> Unit)? = null,
    private val info: ((Entry) -> TileInfo?)? = null,
    private val cardWidthDp: Int? = null,
    /** Sender mit Nummer anzeigen (für die Zahlentasten) */
    private val numbered: Boolean = false
) : RecyclerView.Adapter<EntryAdapter.VH>() {

    var items: List<Entry> = emptyList()
        private set
    private var favKeys: Set<String> = emptySet()

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val imageBox: View = view.findViewById(R.id.imageBox)
        val image: ImageView = view.findViewById(R.id.image)
        val title: TextView = view.findViewById(R.id.title)
        val fav: TextView = view.findViewById(R.id.fav)
        val archive: TextView = view.findViewById(R.id.archive)
        val done: TextView = view.findViewById(R.id.done)
        val sub: TextView = view.findViewById(R.id.sub)
        val bar: ProgressBar = view.findViewById(R.id.bar)
        /** nur bei Senderkarten */
        val time: TextView? = view.findViewById(R.id.time)
    }

    override fun getItemViewType(position: Int) = if (items[position].type == EntryType.LIVE) TYPE_CARD else TYPE_TILE

    fun submit(list: List<Entry>) {
        items = list
        refreshFavorites()
    }

    fun refreshFavorites() {
        favKeys = prefs.favorites().map { it.key }.toSet()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (viewType == TYPE_CARD) R.layout.item_channel_card else R.layout.item_entry
        val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        val v = holder.itemView
        // Feste Breite in waagerechten Reihen (hier gesetzt, weil Ansichten zwischen Reihen wiederverwendet werden)
        cardWidthDp?.let { w ->
            val px = v.dp(if (e.type == EntryType.LIVE) maxOf(w, 300) else w)
            if (v.layoutParams.width != px) v.layoutParams = v.layoutParams.apply { width = px }
        }
        holder.title.text = if (numbered && e.type == EntryType.LIVE) "${position + 1}  ${e.name}" else e.name
        holder.fav.visibility = if (e.key in favKeys) View.VISIBLE else View.GONE
        holder.archive.visibility = if (e.archiveDays > 0) View.VISIBLE else View.GONE

        // Einheitliche Bildgrößen je Art (Senderkarten haben feste Größe)
        if (e.type != EntryType.LIVE) {
            val boxHeight = when (e.type) {
                EntryType.EPISODE -> v.dp(110)
                else -> if (cardWidthDp != null) v.dp((cardWidthDp * 1.45f).toInt() - 12) else v.dp(210)
            }
            holder.imageBox.layoutParams = holder.imageBox.layoutParams.apply { height = boxHeight }
            holder.image.scaleType = ImageView.ScaleType.CENTER_CROP
            holder.image.setPadding(0, 0, 0, 0)
        }
        if (e.icon.isNullOrBlank()) {
            holder.image.setImageResource(R.drawable.placeholder)
        } else {
            holder.image.load(e.icon) {
                placeholder(R.drawable.placeholder)
                error(R.drawable.placeholder)
            }
        }

        val ti = info?.invoke(e)
        holder.sub.text = ti?.text.orEmpty()
        holder.sub.visibility = if (ti?.text.isNullOrBlank()) View.GONE else View.VISIBLE
        val pct = ti?.progress
        val hiddenBar = if (e.type == EntryType.LIVE) View.INVISIBLE else View.GONE
        holder.bar.visibility = if (pct != null && pct > 0 && ti?.done != true) View.VISIBLE else hiddenBar
        holder.time?.text = ti?.time ?: if (e.type == EntryType.LIVE && ti == null) "Kein Programm verfügbar" else ""
        holder.bar.progress = pct ?: 0
        holder.done.visibility = if (ti?.done == true) View.VISIBLE else View.GONE

        v.setOnClickListener { onClick(e, holder.bindingAdapterPosition) }
        if (onLongClick != null) {
            v.setOnLongClickListener { onLongClick.invoke(e); true }
        }
        v.focusZoom(if (e.type == EntryType.LIVE) 1.03f else 1.06f)
    }

    override fun getItemCount() = items.size

    companion object {
        const val TYPE_TILE = 0
        const val TYPE_CARD = 1
    }
}

// ===================== TV: Senderliste (mittlere Spalte) =====================

class LiveRowAdapter(
    private val prefs: Prefs,
    private val onClick: (Entry, Int) -> Unit,
    private val onLongClick: (Entry) -> Unit,
    private val onFocused: (Entry, Int) -> Unit
) : RecyclerView.Adapter<LiveRowAdapter.VH>() {

    var items: List<Entry> = emptyList()
        private set
    private var favKeys: Set<String> = emptySet()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val num: TextView = v.findViewById(R.id.num)
        val logo: ImageView = v.findViewById(R.id.logo)
        val name: TextView = v.findViewById(R.id.name)
        val now: TextView = v.findViewById(R.id.now)
        val bar: ProgressBar = v.findViewById(R.id.bar)
        val marks: TextView = v.findViewById(R.id.marks)
    }

    fun submit(list: List<Entry>) {
        items = list
        favKeys = prefs.favorites().map { it.key }.toSet()
        notifyDataSetChanged()
    }

    fun refresh() {
        favKeys = prefs.favorites().map { it.key }.toSet()
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_live_row, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val e = items[position]
        h.num.text = (position + 1).toString()
        h.name.text = e.name
        if (e.icon.isNullOrBlank()) h.logo.setImageResource(R.drawable.placeholder)
        else h.logo.load(e.icon) { placeholder(R.drawable.placeholder); error(R.drawable.placeholder) }
        val ti = Playback.tileInfo(prefs, e)
        h.now.text = ti?.text ?: "Kein Programm verfügbar"
        val pct = ti?.progress
        h.bar.visibility = if (pct != null) View.VISIBLE else View.INVISIBLE
        h.bar.progress = pct ?: 0
        h.marks.text = listOfNotNull(
            if (e.key in favKeys) "★" else null,
            if (e.archiveDays > 0) "⏪" else null
        ).joinToString(" ")
        h.itemView.setOnClickListener { onClick(e, h.bindingAdapterPosition) }
        h.itemView.setOnLongClickListener { onLongClick(e); true }
        h.itemView.setOnFocusChangeListener { _, has -> if (has) onFocused(e, h.bindingAdapterPosition) }
    }

    override fun getItemCount() = items.size
}

// ===================== Startseite =====================

sealed class HomeItem {
    data class Hero(val entry: Entry, val details: XtreamApi.Details?) : HomeItem()
    data class Row(val id: String, val title: String, val entries: List<Entry>) : HomeItem()
}

class HomeAdapter(
    private val prefs: Prefs,
    private val onClick: (Entry, List<Entry>, String) -> Unit,
    private val onLongClick: (Entry) -> Unit,
    private val info: (Entry) -> TileInfo?,
    private val onHero: (Entry) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<HomeItem> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    fun submit(list: List<HomeItem>) {
        items = list
        notifyDataSetChanged()
    }

    /** Nur die Kacheln neu zeichnen (z. B. neues EPG), ohne den Fokus zu verlieren. */
    fun refreshTiles() = notifyItemRangeChanged(0, itemCount, PAYLOAD_TILES)

    inner class RowVH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val list: RecyclerView = v.findViewById(R.id.rowList)
        var rowId = ""
        var entries: List<Entry> = emptyList()
        var adapter: EntryAdapter? = null
        var width = 0
    }

    class HeroVH(v: View) : RecyclerView.ViewHolder(v) {
        val backdrop: ImageView = v.findViewById(R.id.heroBackdrop)
        val title: TextView = v.findViewById(R.id.heroTitle)
        val meta: TextView = v.findViewById(R.id.heroMeta)
        val plot: TextView = v.findViewById(R.id.heroPlot)
        val button: TextView = v.findViewById(R.id.heroButton)
    }

    override fun getItemViewType(position: Int) = if (items[position] is HomeItem.Hero) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            HeroVH(inf.inflate(R.layout.item_home_hero, parent, false))
        } else {
            val vh = RowVH(inf.inflate(R.layout.item_home_row, parent, false))
            vh.list.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false).apply {
                initialPrefetchItemCount = 6   // nächste Kacheln schon vorbereiten -> flüssiger
            }
            vh.list.setRecycledViewPool(pool)
            vh.list.setHasFixedSize(true)
            vh.list.setItemViewCacheSize(10)
            vh
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_TILES) && holder is RowVH) {
            holder.adapter?.notifyDataSetChanged()
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is HomeItem.Hero -> {
                val h = holder as HeroVH
                val d = item.details
                h.title.text = d?.title ?: item.entry.name
                h.meta.text = listOfNotNull(d?.year, d?.genre, d?.duration, d?.rating?.let { "★ $it" }).joinToString("  ·  ")
                h.meta.visibility = if (h.meta.text.isNullOrBlank()) View.GONE else View.VISIBLE
                h.plot.text = d?.plot.orEmpty()
                val img = d?.backdrop ?: d?.poster ?: item.entry.icon
                if (img.isNullOrBlank()) h.backdrop.setImageDrawable(null) else h.backdrop.load(img) { crossfade(true) }
                h.button.setOnClickListener { onHero(item.entry) }
                h.button.focusZoom(1.05f)
            }
            is HomeItem.Row -> {
                val h = holder as RowVH
                h.title.text = item.title
                h.rowId = item.id
                h.entries = item.entries
                val first = item.entries.firstOrNull()?.type
                val w = when (first) {
                    EntryType.LIVE -> 300
                    EntryType.EPISODE -> 180
                    else -> 135
                }
                if (h.adapter == null || h.width != w) {
                    h.width = w
                    h.adapter = EntryAdapter(
                        prefs,
                        { e, _ -> onClick(e, h.entries, h.rowId) },
                        onLongClick, info, w
                    )
                    h.list.adapter = h.adapter
                }
                h.adapter?.submit(item.entries)
            }
        }
    }

    override fun getItemCount() = items.size

    companion object {
        private const val PAYLOAD_TILES = "tiles"
    }
}
