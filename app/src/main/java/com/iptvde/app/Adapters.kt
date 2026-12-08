package com.iptvde.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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

class CategoryAdapter(
    private val onClick: (Category) -> Unit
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
        val rv = parent as? RecyclerView
        val lm = rv?.layoutManager as? LinearLayoutManager
        if (lm?.orientation == RecyclerView.HORIZONTAL) {
            v.layoutParams = v.layoutParams.apply { width = ViewGroup.LayoutParams.WRAP_CONTENT }
        }
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        holder.text.text = c.name
        holder.itemView.isSelected = c.id == selectedId
        holder.itemView.setOnClickListener { onClick(c) }
        holder.itemView.focusZoom(1.03f)
    }

    override fun getItemCount() = items.size
}

class EntryAdapter(
    private val prefs: Prefs,
    private val onClick: (Entry, Int) -> Unit,
    private val onLongClick: ((Entry) -> Unit)? = null,
    /** Zusatzzeile, z. B. die laufende Sendung */
    private val subtitle: ((Entry) -> String?)? = null
) : RecyclerView.Adapter<EntryAdapter.VH>() {

    var items: List<Entry> = emptyList()
        private set
    private var favKeys: Set<String> = emptySet()

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.image)
        val title: TextView = view.findViewById(R.id.title)
        val fav: TextView = view.findViewById(R.id.fav)
        val archive: TextView = view.findViewById(R.id.archive)
        val sub: TextView = view.findViewById(R.id.sub)
    }

    fun submit(list: List<Entry>) {
        items = list
        refreshFavorites()
    }

    fun refreshFavorites() {
        favKeys = prefs.favorites().map { it.key }.toSet()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_entry, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        holder.title.text = e.name
        holder.fav.visibility = if (e.key in favKeys) View.VISIBLE else View.GONE
        holder.archive.visibility = if (e.archiveDays > 0) View.VISIBLE else View.GONE
        val sub = subtitle?.invoke(e)
        holder.sub.text = sub.orEmpty()
        holder.sub.visibility = if (sub.isNullOrBlank()) View.GONE else View.VISIBLE
        holder.image.scaleType =
            if (e.type == EntryType.LIVE) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        if (e.icon.isNullOrBlank()) {
            holder.image.setImageResource(R.drawable.placeholder)
        } else {
            holder.image.load(e.icon) {
                crossfade(true)
                placeholder(R.drawable.placeholder)
                error(R.drawable.placeholder)
            }
        }
        holder.itemView.setOnClickListener { onClick(e, holder.bindingAdapterPosition) }
        if (onLongClick != null) {
            holder.itemView.setOnLongClickListener { onLongClick.invoke(e); true }
        }
        holder.itemView.focusZoom()
    }

    override fun getItemCount() = items.size
}
