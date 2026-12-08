package com.iptvde.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Programm eines Senders: vergangene Sendungen aus dem Archiv abspielen, aktuelle live. */
class EpgActivity : AppCompatActivity() {

    private lateinit var api: XtreamApi
    private lateinit var entry: Entry
    private lateinit var status: TextView
    private lateinit var list: RecyclerView
    private val adapter = ProgrammeAdapter { p -> onProgramme(p) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_epg)
        api = XtreamApi(Prefs(this))
        entry = intent.getStringExtra(EXTRA_ENTRY)?.let { Entry.fromJson(JSONObject(it)) } ?: run { finish(); return }

        findViewById<TextView>(R.id.title).text = entry.name
        status = findViewById(R.id.status)
        val progress = findViewById<ProgressBar>(R.id.progress)
        list = findViewById(R.id.programmeList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        adapter.archiveDays = entry.archiveDays

        findViewById<View>(R.id.btnLive).apply {
            setOnClickListener { playLive() }
            focusZoom(1.04f)
        }

        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            var progs = Epg.programmes(entry)
            var source = "EPG"
            if (progs.isEmpty() || entry.archiveDays > 0 && progs.none { it.stop < System.currentTimeMillis() }) {
                // Ersatz: Programm direkt vom Anbieter (enthält auch Archiv-Kennzeichen)
                val provider = runCatching { api.providerEpg(entry.id) }.getOrDefault(emptyList())
                if (provider.isNotEmpty()) {
                    progs = provider; source = "Anbieter"
                }
            }
            progress.visibility = View.GONE
            show(progs, source)
        }
    }

    private fun show(all: List<Epg.Programme>, source: String) {
        val now = System.currentTimeMillis()
        val day = 24L * 3600 * 1000
        val from = now - (if (entry.archiveDays > 0) entry.archiveDays * day else 6L * 3600 * 1000)
        val progs = all.filter { it.stop >= from && it.start <= now + day }
        adapter.submit(progs)
        val archiveText = if (entry.archiveDays > 0) "Archiv: ${entry.archiveDays} Tage" else "kein Archiv"
        status.text = if (progs.isEmpty()) "Kein Programm gefunden ($archiveText)."
        else "${progs.size} Sendungen · Quelle: $source · $archiveText"

        val idx = progs.indexOfFirst { it.stop > now }.coerceAtLeast(0)
        if (progs.isNotEmpty()) {
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx, 120)
            list.post { list.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() }
        }
    }

    private fun canPlayArchive(p: Epg.Programme, now: Long): Boolean {
        if (entry.archiveDays <= 0 || p.archive == false) return false
        return p.start >= now - entry.archiveDays * 24L * 3600 * 1000
    }

    private fun onProgramme(p: Epg.Programme) {
        val now = System.currentTimeMillis()
        when {
            p.start > now -> Toast.makeText(this, "Läuft erst um ${hm(p.start)} Uhr", Toast.LENGTH_SHORT).show()
            p.stop > now -> {
                if (canPlayArchive(p, now)) {
                    AlertDialog.Builder(this)
                        .setTitle(p.title)
                        .setItems(arrayOf("▶ Live ansehen", "⏪ Von Anfang an (Archiv)")) { _, which ->
                            if (which == 0) playLive() else playArchive(p)
                        }.show()
                } else playLive()
            }
            canPlayArchive(p, now) -> playArchive(p)
            else -> Toast.makeText(this, "Für diese Sendung gibt es kein Archiv", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playLive() {
        PlayerQueue.set(listOf(PlayItem(entry.name, api.urlFor(entry), entry)), 0, isLive = true)
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun playArchive(p: Epg.Programme) {
        val title = "⏪ ${p.title} (${dayHm(p.start)})"
        PlayerQueue.set(listOf(PlayItem(title, api.archiveUrl(entry, p.start, p.stop))), 0, isLive = false)
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    companion object {
        const val EXTRA_ENTRY = "entry"
        fun hm(t: Long): String = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(t))
        fun dayHm(t: Long): String = SimpleDateFormat("EE dd.MM. HH:mm", Locale.GERMANY).format(Date(t))
    }
}

class ProgrammeAdapter(private val onClick: (Epg.Programme) -> Unit) :
    RecyclerView.Adapter<ProgrammeAdapter.VH>() {

    private var items: List<Epg.Programme> = emptyList()
    var archiveDays = 0

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val time: TextView = v.findViewById(R.id.time)
        val title: TextView = v.findViewById(R.id.title)
        val desc: TextView = v.findViewById(R.id.desc)
        val badge: TextView = v.findViewById(R.id.badge)
    }

    fun submit(list: List<Epg.Programme>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_programme, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val p = items[position]
        val now = System.currentTimeMillis()
        h.time.text = "${EpgActivity.dayHm(p.start)} – ${EpgActivity.hm(p.stop)}"
        h.title.text = p.title
        h.desc.text = p.desc.orEmpty()
        h.desc.visibility = if (p.desc.isNullOrBlank()) View.GONE else View.VISIBLE
        val archiveOk = archiveDays > 0 && p.archive != false &&
            p.start >= now - archiveDays * 24L * 3600 * 1000
        when {
            p.start <= now && p.stop > now -> { h.badge.text = "● LIVE"; h.badge.visibility = View.VISIBLE }
            p.stop <= now && archiveOk -> { h.badge.text = "⏪ Archiv"; h.badge.visibility = View.VISIBLE }
            else -> h.badge.visibility = View.GONE
        }
        h.itemView.alpha = if (p.stop <= now && !archiveOk) 0.55f else 1f
        h.itemView.setOnClickListener { onClick(p) }
        h.itemView.focusZoom(1.02f)
    }

    override fun getItemCount() = items.size
}
