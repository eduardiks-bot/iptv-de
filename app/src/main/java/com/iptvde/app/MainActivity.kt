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
    private lateinit var tabs: Map<Section, TextView>

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var entryAdapter: EntryAdapter

    private var section = Section.LIVE
    private var data: Repo.SectionData? = null
    private var selectedCategory: String = ALL
    private var loadJob: Job? = null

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

        tabs = mapOf(
            Section.LIVE to findViewById<TextView>(R.id.tabLive),
            Section.MOVIES to findViewById<TextView>(R.id.tabMovies),
            Section.SERIES to findViewById<TextView>(R.id.tabSeries),
            Section.FAVORITES to findViewById<TextView>(R.id.tabFav)
        )
        tabs.forEach { (s, v) -> v.setOnClickListener { showSection(s) }; v.focusZoom(1.04f) }

        findViewById<View>(R.id.btnReload).setOnClickListener { showSection(section, force = true) }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }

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
        entryAdapter = EntryAdapter(prefs, ::openEntry, ::toggleFavorite)
        entryGrid.adapter = entryAdapter

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = updateEntries()
        })

        showSection(Section.LIVE)
        tabs[Section.LIVE]?.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (::entryAdapter.isInitialized) {
            if (section == Section.FAVORITES) showSection(Section.FAVORITES) else entryAdapter.refreshFavorites()
        }
    }

    private fun showSection(s: Section, force: Boolean = false) {
        section = s
        selectedCategory = ALL
        tabs.forEach { (key, v) -> v.isSelected = key == s }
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
                data = d
                val cats = listOf(Category(ALL, "Alle")) + d.categories
                categoryAdapter.submit(cats, ALL)
                updateEntries()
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

    private fun updateEntries() {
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
        entryGrid.scrollToPosition(0)
        status.text = "${list.size} Einträge"
    }

    private fun openEntry(e: Entry, position: Int) {
        when (e.type) {
            EntryType.LIVE -> {
                // Alle sichtbaren Sender als Liste übergeben -> Umschalten mit Hoch/Runter
                val lives = entryAdapter.items.filter { it.type == EntryType.LIVE }
                val idx = lives.indexOfFirst { it.key == e.key }.coerceAtLeast(0)
                PlayerQueue.set(lives.map { PlayItem(it.name, api.urlFor(it)) }, idx, isLive = true)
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

    companion object {
        private const val ALL = "__all__"
    }
}
