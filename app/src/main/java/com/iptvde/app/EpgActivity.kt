package com.iptvde.app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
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
            if (progs.isEmpty() || entry.archiveDays > 0) {
                // Programm vom Anbieter: deckt das ganze Archiv ab (externes EPG oft nur 1–2 Tage zurück)
                val provider = runCatching { api.providerEpg(entry.id) }.getOrDefault(emptyList())
                if (provider.isNotEmpty()) {
                    if (progs.isEmpty()) {
                        progs = provider; source = "Anbieter"
                    } else {
                        val firstStart = progs.first().start
                        val older = provider.filter { it.stop <= firstStart }
                        if (older.isNotEmpty()) {
                            progs = older + progs; source = "EPG + Anbieter"
                        }
                    }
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

    private fun onProgramme(p: Epg.Programme) = Playback.onProgramme(this, api, entry, p) { playLive() }

    private fun playLive() = Playback.playLive(this, api, listOf(entry), 0)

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
