package com.iptvde.app

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.launch

/**
 * Senderliste bearbeiten (gedacht fürs Handy):
 * Sender ein-/ausblenden, Favoriten markieren und sortieren, danach an den Fernseher senden.
 */
class ChannelEditorActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: XtreamApi
    private lateinit var adapter: EditorAdapter
    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var tabAll: TextView
    private lateinit var tabFav: TextView

    private var all: List<Entry> = emptyList()
    private var showFavs = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_channel_editor)
        prefs = Prefs(this)
        api = XtreamApi(prefs)
        status = findViewById(R.id.status)
        search = findViewById(R.id.search)
        tabAll = findViewById(R.id.tabAll)
        tabFav = findViewById(R.id.tabFav)
        val progress = findViewById<ProgressBar>(R.id.progress)

        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        adapter = EditorAdapter(prefs, ::render)
        list.adapter = adapter

        tabAll.setOnClickListener { showFavs = false; render() }
        tabFav.setOnClickListener { showFavs = true; render() }
        findViewById<View>(R.id.btnSend).setOnClickListener {
            startActivity(Intent(this, BackupActivity::class.java))
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = render()
        })

        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val raw = Repo.load(applicationContext, api, prefs, Section.LIVE)
                // Alle Sender, auch ausgeblendete – jeweils nur die beste Version
                all = Channels.process(raw, prefs, applyHidden = false).entries.distinctBy { it.id }
                render()
            } catch (e: Exception) {
                status.text = "Fehler beim Laden: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    private fun render() {
        tabAll.isSelected = !showFavs
        tabFav.isSelected = showFavs
        search.visibility = if (showFavs) View.GONE else View.VISIBLE
        val hidden = prefs.hiddenChannels()
        val favs = prefs.favorites().filter { it.type == EntryType.LIVE }
        if (showFavs) {
            adapter.submit(favs, reorder = true)
            status.text = if (favs.isEmpty()) "Noch keine Favoriten – im Reiter „Alle Sender“ mit ☆ markieren."
            else "${favs.size} Favoriten · Reihenfolge mit ▲ ▼ ändern (so erscheinen sie am TV)"
        } else {
            val q = XtreamApi.norm(search.text.toString())
            val list = if (q.isEmpty()) all else all.filter { XtreamApi.norm(it.name).contains(q) }
            adapter.submit(list, reorder = false)
            status.text = "${all.size} Sender · ${hidden.size} ausgeblendet · ${favs.size} Favoriten"
        }
    }
}

class EditorAdapter(
    private val prefs: Prefs,
    private val onChanged: () -> Unit
) : RecyclerView.Adapter<EditorAdapter.VH>() {

    private var items: List<Entry> = emptyList()
    private var reorder = false
    private var hiddenKeys: Set<String> = emptySet()
    private var favKeys: Set<String> = emptySet()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val logo: ImageView = v.findViewById(R.id.logo)
        val name: TextView = v.findViewById(R.id.name)
        val visible: TextView = v.findViewById(R.id.btnVisible)
        val fav: TextView = v.findViewById(R.id.btnFav)
        val up: TextView = v.findViewById(R.id.btnUp)
        val down: TextView = v.findViewById(R.id.btnDown)
    }

    fun submit(list: List<Entry>, reorder: Boolean) {
        items = list
        this.reorder = reorder
        hiddenKeys = prefs.hiddenChannels().keys
        favKeys = prefs.favorites().map { it.key }.toSet()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_editor_row, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val e = items[position]
        val key = Channels.groupKey(e)
        val isHidden = key in hiddenKeys
        val isFav = e.key in favKeys
        h.name.text = if (reorder) "${position + 1}.  ${e.name}" else e.name
        h.name.alpha = if (isHidden) 0.45f else 1f
        if (e.icon.isNullOrBlank()) h.logo.setImageResource(R.drawable.placeholder)
        else h.logo.load(e.icon) { placeholder(R.drawable.placeholder); error(R.drawable.placeholder) }

        h.visible.text = if (isHidden) "🚫" else "👁"
        h.visible.visibility = if (reorder) View.GONE else View.VISIBLE
        h.visible.setOnClickListener {
            val m = prefs.hiddenChannels().toMutableMap()
            if (isHidden) m.remove(key) else m[key] = e.name
            prefs.setHiddenChannels(m)
            onChanged()
        }

        h.fav.text = if (isFav) "★" else "☆"
        h.fav.setOnClickListener {
            prefs.toggleFavorite(e)
            onChanged()
        }

        h.up.visibility = if (reorder) View.VISIBLE else View.GONE
        h.down.visibility = if (reorder) View.VISIBLE else View.GONE
        h.up.setOnClickListener { prefs.moveFavorite(e, -1); onChanged() }
        h.down.setOnClickListener { prefs.moveFavorite(e, +1); onChanged() }
    }

    override fun getItemCount() = items.size
}
