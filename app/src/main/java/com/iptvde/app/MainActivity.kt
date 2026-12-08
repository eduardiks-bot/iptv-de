package com.iptvde.app

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: XtreamApi

    private lateinit var categoryList: RecyclerView
    private lateinit var entryGrid: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var btnCheck: TextView
    private lateinit var tabs: Map<Section, TextView>

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var entryAdapter: EntryAdapter

    private var section = Section.LIVE
    /** angezeigte Daten (bei Live: gefiltert und ohne Duplikate) */
    private var data: Repo.SectionData? = null
    /** ungefilterte Live-Liste vom Server */
    private var rawLive: Repo.SectionData? = null
    private var selectedCategory: String = ALL
    private var loadJob: Job? = null
    private var checkJob: Job? = null
    private var lastCount = ""

    private val epgListener: () -> Unit = {
        if (::entryAdapter.isInitialized && (section == Section.LIVE || section == Section.FAVORITES)) {
            entryAdapter.notifyDataSetChanged()
            if (checkJob?.isActive != true) status.text = listOf(lastCount, Epg.status).filter { it.isNotBlank() }.joinToString(" · ")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (!prefs.isConfigured) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        api = XtreamApi(prefs)
        setContentView(R.layout.activity_main)

        categoryList = findViewById(R.id.categoryList)
        entryGrid = findViewById(R.id.entryGrid)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        search = findViewById(R.id.search)
        btnCheck = findViewById(R.id.btnCheck)

        tabs = mapOf(
            Section.LIVE to findViewById<TextView>(R.id.tabLive),
            Section.MOVIES to findViewById<TextView>(R.id.tabMovies),
            Section.SERIES to findViewById<TextView>(R.id.tabSeries),
            Section.FAVORITES to findViewById<TextView>(R.id.tabFav)
        )
        tabs.forEach { (s, v) -> v.setOnClickListener { showSection(s) }; v.focusZoom(1.04f) }

        findViewById<View>(R.id.btnReload).setOnClickListener {
            if (section == Section.LIVE) lifecycleScope.launch {
                rawLive?.let { Epg.load(applicationContext, prefs, it.entries, force = true) }
            }
            showSection(section, force = true)
        }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        btnCheck.setOnClickListener { toggleCheck() }

        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        categoryList.layoutManager = LinearLayoutManager(
            this, if (portrait) RecyclerView.HORIZONTAL else RecyclerView.VERTICAL, false
        )
        categoryAdapter = CategoryAdapter { c ->
            selectedCategory = c.id
            categoryAdapter.select(c.id)
            updateEntries()
        }
        categoryList.adapter = categoryAdapter

        entryGrid.layoutManager = GridLayoutManager(this, 3)
        entryGrid.post {
            val dp = resources.displayMetrics.density
            val span = (entryGrid.width / (150 * dp)).toInt().coerceAtLeast(2)
            (entryGrid.layoutManager as GridLayoutManager).spanCount = span
        }
        entryAdapter = EntryAdapter(prefs, ::openEntry, ::onLongPress, ::nowPlaying)
        entryGrid.adapter = entryAdapter

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = updateEntries()
        })

        Epg.addListener(epgListener)
        showSection(Section.LIVE)
        tabs[Section.LIVE]?.requestFocus()
    }

    override fun onDestroy() {
        Epg.removeListener(epgListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (!::entryAdapter.isInitialized) return
        when (section) {
            Section.FAVORITES -> showSection(Section.FAVORITES)
            Section.LIVE -> {
                // Einstellungen könnten sich geändert haben (Filter für tote Sender / Duplikate)
                rawLive?.let { applyLive(it, keepCategory = true) } ?: entryAdapter.refreshFavorites()
            }
            else -> entryAdapter.refreshFavorites()
        }
    }

    private fun nowPlaying(e: Entry): String? {
        if (e.type != EntryType.LIVE) return null
        val cur = Epg.nowNext(e).first ?: return null
        return "▶ ${EpgActivity.hm(cur.start)} ${cur.title}"
    }

    private fun showSection(s: Section, force: Boolean = false) {
        section = s
        selectedCategory = ALL
        tabs.forEach { (key, v) -> v.isSelected = key == s }
        btnCheck.visibility = if (s == Section.LIVE) View.VISIBLE else View.GONE
        loadJob?.cancel()

        if (s == Section.FAVORITES) {
            val favs = prefs.favorites()
            val groups = listOf(
                Category(ALL, "Alle"),
                Category(EntryType.LIVE.name, "Sender"),
                Category(EntryType.MOVIE.name, "Filme"),
                Category(EntryType.SERIES.name, "Serien")
            )
            data = Repo.SectionData(groups, favs)
            categoryAdapter.submit(groups, ALL)
            progress.visibility = View.GONE
            updateEntries()
            if (favs.isEmpty()) status.text = "Noch keine Favoriten. Lange auf OK / lange tippen, um etwas hinzuzufügen."
            return
        }

        data = null
        categoryAdapter.submit(emptyList(), null)
        entryAdapter.submit(emptyList())
        progress.visibility = View.VISIBLE
        status.text = "Lade deutsche Inhalte …"
        loadJob = lifecycleScope.launch {
            try {
                val d = Repo.load(api, prefs, s, force)
                if (section != s) return@launch
                if (s == Section.LIVE) {
                    rawLive = d
                    applyLive(d, keepCategory = false)
                    // EPG im Hintergrund laden (eigener Job, läuft weiter beim Tab-Wechsel)
                    lifecycleScope.launch { Epg.load(applicationContext, prefs, d.entries) }
                } else {
                    data = d
                    categoryAdapter.submit(listOf(Category(ALL, "Alle")) + d.categories, ALL)
                    updateEntries()
                }
                if (d.categories.isEmpty()) {
                    status.text = "Keine passenden Kategorien gefunden. Filterbegriffe in den Einstellungen prüfen."
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "Fehler beim Laden: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (section == s) progress.visibility = View.GONE
            }
        }
    }

    /** Live-Liste filtern (tote Sender, Duplikate) und anzeigen. */
    private fun applyLive(raw: Repo.SectionData, keepCategory: Boolean) {
        val d = Channels.process(raw, prefs)
        data = d
        if (!keepCategory || d.categories.none { it.id == selectedCategory }) selectedCategory = ALL
        categoryAdapter.submit(listOf(Category(ALL, "Alle")) + d.categories, selectedCategory)
        updateEntries(scrollTop = !keepCategory)
    }

    private fun updateEntries(scrollTop: Boolean = true) {
        val d = data ?: return
        val q = XtreamApi.norm(search.text.toString())
        var list = d.entries
        if (q.isNotEmpty()) {
            list = list.filter { XtreamApi.norm(it.name).contains(q) }
        } else if (selectedCategory != ALL) {
            list = if (section == Section.FAVORITES) {
                list.filter { it.type.name == selectedCategory }
            } else {
                list.filter { it.categoryId == selectedCategory }
            }
        }
        if (selectedCategory == ALL || q.isNotEmpty()) list = list.distinctBy { it.key }
        entryAdapter.submit(list)
        if (scrollTop) entryGrid.scrollToPosition(0)
        lastCount = "${list.size} Einträge"
        if (section == Section.LIVE) {
            val raw = rawLive?.entries?.distinctBy { it.id }?.size ?: 0
            val shown = d.entries.distinctBy { it.id }.size
            if (raw > shown) lastCount += " (${raw - shown} ausgeblendet)"
            if (prefs.lastCheck == 0L) lastCount += " · Tipp: ✓ Prüfen blendet tote Sender aus"
        }
        if (checkJob?.isActive != true) {
            status.text = listOf(lastCount, if (section == Section.LIVE) Epg.status else "")
                .filter { it.isNotBlank() }.joinToString(" · ")
        }
    }

    private fun openEntry(e: Entry, position: Int) {
        when (e.type) {
            EntryType.LIVE -> {
                // Alle sichtbaren Sender als Liste übergeben -> Umschalten mit Hoch/Runter
                val lives = entryAdapter.items.filter { it.type == EntryType.LIVE }
                val idx = lives.indexOfFirst { it.key == e.key }.coerceAtLeast(0)
                PlayerQueue.set(lives.map { PlayItem(it.name, api.urlFor(it), it) }, idx, isLive = true)
                startActivity(Intent(this, PlayerActivity::class.java))
            }
            EntryType.MOVIE, EntryType.EPISODE -> {
                PlayerQueue.set(listOf(PlayItem(e.name, api.urlFor(e))), 0, isLive = false)
                startActivity(Intent(this, PlayerActivity::class.java))
            }
            EntryType.SERIES -> {
                startActivity(Intent(this, SeriesActivity::class.java)
                    .putExtra(SeriesActivity.EXTRA_ID, e.id)
                    .putExtra(SeriesActivity.EXTRA_NAME, e.name))
            }
        }
    }

    /** Lange drücken: bei Sendern ein Menü (Live / Programm & Archiv / Favorit), sonst Favorit umschalten. */
    private fun onLongPress(e: Entry) {
        if (e.type != EntryType.LIVE) {
            toggleFavorite(e); return
        }
        val favText = if (prefs.isFavorite(e)) "★ Aus Favoriten entfernen" else "☆ Zu Favoriten hinzufügen"
        val archiveText = if (e.archiveDays > 0) "📅 Programm & Archiv (${e.archiveDays} Tage)" else "📅 Programm"
        AlertDialog.Builder(this)
            .setTitle(e.name)
            .setItems(arrayOf("▶ Live ansehen", archiveText, favText)) { _, which ->
                when (which) {
                    0 -> openEntry(e, 0)
                    1 -> startActivity(Intent(this, EpgActivity::class.java)
                        .putExtra(EpgActivity.EXTRA_ENTRY, e.toJson().toString()))
                    2 -> toggleFavorite(e)
                }
            }.show()
    }

    private fun toggleFavorite(e: Entry) {
        if (e.type == EntryType.EPISODE) return
        val nowFav = prefs.toggleFavorite(e)
        Toast.makeText(this,
            if (nowFav) "„${e.name}“ zu Favoriten hinzugefügt" else "„${e.name}“ aus Favoriten entfernt",
            Toast.LENGTH_SHORT).show()
        if (section == Section.FAVORITES) {
            data = Repo.SectionData(data?.categories ?: emptyList(), prefs.favorites())
            updateEntries()
        } else {
            entryAdapter.refreshFavorites()
        }
    }

    /** Senderprüfung starten bzw. abbrechen. */
    private fun toggleCheck() {
        if (checkJob?.isActive == true) {
            checkJob?.cancel()
            btnCheck.text = "✓ Prüfen"
            status.text = "Prüfung abgebrochen."
            return
        }
        val raw = rawLive ?: return
        btnCheck.text = "✕ Stopp"
        status.text = "Prüfe Sender … (max. ${prefs.maxConn.coerceIn(1, 3)} gleichzeitig)"
        checkJob = lifecycleScope.launch {
            try {
                val (ok, bad) = Channels.check(api, prefs, raw.entries) { done, total ->
                    runOnUiThread { status.text = "Prüfe Sender $done / $total … (✕ Stopp zum Abbrechen)" }
                }
                btnCheck.text = "✓ Prüfen"
                applyLive(raw, keepCategory = true)
                status.text = "Prüfung fertig: $ok funktionieren, $bad gehen nicht" +
                    if (prefs.hideDead) " (ausgeblendet)." else "."
            } catch (e: kotlinx.coroutines.CancellationException) {
                btnCheck.text = "✓ Prüfen"
                applyLive(raw, keepCategory = true)
                throw e
            }
        }
    }

    companion object {
        private const val ALL = "__all__"
    }
}
