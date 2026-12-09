package com.iptvde.app

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewParent
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: XtreamApi

    private lateinit var browse: View
    private lateinit var homeList: RecyclerView
    private lateinit var categoryList: RecyclerView
    private lateinit var entryGrid: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var btnCheck: TextView
    private lateinit var btnProfile: TextView
    private lateinit var btnSort: TextView
    private lateinit var tabs: Map<Section, TextView>
    private lateinit var sideMenu: View
    private lateinit var menuShade: View
    private lateinit var sectionTitle: TextView

    private lateinit var homeAdapter: HomeAdapter
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var entryAdapter: EntryAdapter

    private var section = Section.HOME
    /** angezeigte Daten (bei Live: gefiltert und ohne Duplikate) */
    private var data: Repo.SectionData? = null
    /** ungefilterte Live-Liste vom Server */
    private var rawLive: Repo.SectionData? = null
    private var selectedCategory: String = ALL
    private var loadJob: Job? = null
    private var checkJob: Job? = null
    private var checkIsAuto = false
    private var checkConfirmed = false
    private var lastCount = ""
    private var autoStarted = false
    private val liveMutex = Mutex()

    private var heroEntry: Entry? = null
    private var heroDetails: XtreamApi.Details? = null

    private val handler = Handler(Looper.getMainLooper())
    private var numberBuffer = ""
    private val numberRun = Runnable { jumpToNumber() }

    private val epgListener: () -> Unit = {
        if (::entryAdapter.isInitialized) {
            // Kacheln nur neu zeichnen, wenn das EPG fertig ist (sonst springt auf dem TV der Fokus)
            if (Epg.status.startsWith("EPG:")) {
                when {
                    section == Section.HOME -> homeAdapter.refreshTiles()
                    tvLive() -> { liveRowAdapter.refresh(); focusedLive?.let { showLiveInfo(it, focusedLivePos) } }
                    else -> entryAdapter.notifyItemRangeChanged(0, entryAdapter.itemCount)
                }
            }
            if (checkJob?.isActive != true) showStatus()
        }
    }
    private var tv = false
    private var firstFocusDone = false

    // ----- Fernseher: Live-TV in drei Spalten -----
    private var liveTv: View? = null
    private var liveCats: RecyclerView? = null
    private var liveChannels: RecyclerView? = null
    private var previewView: PlayerView? = null
    private var previewHint: TextView? = null
    private lateinit var liveRowAdapter: LiveRowAdapter
    private lateinit var liveCatAdapter: CategoryAdapter
    private var preview: ExoPlayer? = null
    private var previewEntry: Entry? = null
    private var focusedLive: Entry? = null
    private var focusedLivePos = 0
    private val previewRun = Runnable { startPreview() }
    private var catFocusRun: Runnable? = null

    /** Live-TV im TV-Layout (drei Spalten) aktiv? */
    private fun tvLive() = tv && liveTv != null && section == Section.LIVE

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
        tv = isTv()

        browse = findViewById(R.id.browse)
        homeList = findViewById(R.id.homeList)
        categoryList = findViewById(R.id.categoryList)
        entryGrid = findViewById(R.id.entryGrid)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        search = findViewById(R.id.search)
        btnCheck = findViewById(R.id.btnCheck)
        btnProfile = findViewById(R.id.btnProfile)
        btnSort = findViewById(R.id.btnSort)
        btnSort.setOnClickListener { sortDialog() }
        findViewById<View>(R.id.btnSearchAll).apply {
            setOnClickListener { startActivity(Intent(this@MainActivity, SearchActivity::class.java)) }
            focusZoom(1.04f)
        }

        // Seitenmenü
        sideMenu = findViewById(R.id.sideMenu)
        menuShade = findViewById(R.id.menuShade)
        sectionTitle = findViewById(R.id.sectionTitle)
        menuShade.setOnClickListener { closeMenu() }
        findViewById<View>(R.id.btnMenu).apply {
            setOnClickListener { if (menuOpen()) closeMenu() else openMenu() }
            focusZoom(1.05f)
        }
        tabs = mapOf(
            Section.HOME to findViewById<TextView>(R.id.menuHome),
            Section.LIVE to findViewById<TextView>(R.id.menuLive),
            Section.MOVIES to findViewById<TextView>(R.id.menuMovies),
            Section.SERIES to findViewById<TextView>(R.id.menuSeries),
            Section.FAVORITES to findViewById<TextView>(R.id.menuFav)
        )
        tabs.forEach { (s, v) -> v.setOnClickListener { closeMenu(); showSection(s) } }
        findViewById<View>(R.id.menuGuide).setOnClickListener {
            closeMenu(); startActivity(Intent(this@MainActivity, GuideActivity::class.java))
        }
        findViewById<View>(R.id.menuSearch).setOnClickListener {
            closeMenu(); startActivity(Intent(this@MainActivity, SearchActivity::class.java))
        }
        findViewById<View>(R.id.menuProfile).setOnClickListener { closeMenu(); profileDialog() }
        findViewById<View>(R.id.menuEdit).setOnClickListener {
            closeMenu(); startActivity(Intent(this@MainActivity, ChannelEditorActivity::class.java))
        }
        findViewById<View>(R.id.menuReceive).setOnClickListener {
            closeMenu()
            startActivity(Intent(this@MainActivity, BackupActivity::class.java).putExtra(BackupActivity.EXTRA_AUTO_RECEIVE, true))
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    menuOpen() -> { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true } // 2× Zurück = beenden
                    else -> openMenu()
                }
            }
        })

        findViewById<View>(R.id.btnReload).setOnClickListener {
            if (section == Section.LIVE || section == Section.HOME) {
                lifecycleScope.launch { rawLive?.let { Epg.load(applicationContext, prefs, it.entries, force = true) } }
            }
            showSection(section, force = true)
        }
        findViewById<View>(R.id.btnSettings).setOnClickListener {
            closeMenu()
            startActivity(Intent(this, LoginActivity::class.java))
        }
        btnProfile.setOnClickListener { profileDialog() }
        btnCheck.setOnClickListener { toggleCheck(auto = false) }
        updateProfileButton()

        // Startseite
        homeList.layoutManager = LinearLayoutManager(this)
        homeAdapter = HomeAdapter(prefs, ::onHomeClick, ::onLongPress, ::tileInfo) { openDetails(it) }
        homeList.adapter = homeAdapter

        // Kategorien + Raster
        categoryList.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        categoryAdapter = CategoryAdapter(onClick = { c -> selectCategory(c.id) }, onLongClick = { c -> categoryMenu(c) })
        categoryList.adapter = categoryAdapter

        val grid = GridLayoutManager(this, 4)
        entryGrid.layoutManager = grid
        entryAdapter = EntryAdapter(prefs, ::openEntry, ::onLongPress, ::tileInfo, numbered = true)
        entryGrid.adapter = entryAdapter
        entryGrid.setHasFixedSize(true)
        liveTv = findViewById(R.id.liveTv)
        if (tv && liveTv != null) {
            setupTvLive()
        } else {
            liveTv = null
        }
        entryGrid.setItemViewCacheSize(24)
        homeList.setItemViewCacheSize(8)
        // Raster in 150-dp-Spalten; Senderkarten sind doppelt so breit
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                val e = entryAdapter.items.getOrNull(position) ?: return 1
                return if (e.type == EntryType.LIVE) minOf(2, grid.spanCount) else 1
            }
        }
        entryGrid.post {
            val dp = resources.displayMetrics.density
            grid.spanCount = (entryGrid.width / (150 * dp)).toInt().coerceAtLeast(2)
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = updateEntries()
        })

        Epg.addListener(epgListener)
        showCrashReport()
        val wantAutoStart = savedInstanceState == null && prefs.autoStartLast
        showSection(Section.HOME)
        homeList.requestFocus()

        // Sender im Hintergrund laden: EPG, letzter Sender, automatische Prüfung
        lifecycleScope.launch { ensureLive(autoStart = wantAutoStart) }
        checkForUpdate()
    }

    /**
     * App nicht mehr sichtbar: Senderprüfung sofort stoppen.
     * Sonst belegt sie im Hintergrund die (oft einzige) erlaubte Verbindung,
     * und auf anderen Geräten (z. B. dem TV) startet kein Sender mehr.
     */
    override fun onStop() {
        super.onStop()
        stopPreview()
        if (checkJob?.isActive == true && !PlayerActivity.active) {
            checkJob?.cancel()
            btnCheck.text = "✓ Prüfen"
            status.text = "Senderprüfung abgebrochen (App war im Hintergrund)."
        }
    }

    override fun onDestroy() {
        Epg.removeListener(epgListener)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (!::entryAdapter.isInitialized) return
        updateProfileButton()
        when (section) {
            Section.HOME -> renderHome()
            Section.FAVORITES -> showSection(Section.FAVORITES)
            Section.LIVE -> rawLive?.let { applyLive(it, keepCategory = true) } ?: entryAdapter.refreshFavorites()
            else -> entryAdapter.refreshFavorites()
        }
        // Vorschau wieder starten, wenn man aus dem Vollbild zurückkommt
        if (tvLive() && focusedLive != null) {
            handler.removeCallbacks(previewRun)
            handler.postDelayed(previewRun, 1200)
        }
    }

    private fun tileInfo(e: Entry): TileInfo? = Playback.tileInfo(prefs, e)

    // ===================== Laden =====================

    /** Lädt die Live-Liste einmal (oder neu) und stößt EPG, Autostart und Prüfung an. */
    private suspend fun ensureLive(force: Boolean = false, autoStart: Boolean = false): Repo.SectionData? {
        val d = liveMutex.withLock {
            if (!force) rawLive?.let { return@withLock it }
            try {
                Repo.load(applicationContext, api, prefs, Section.LIVE, force).also { loaded ->
                    rawLive = loaded
                    lifecycleScope.launch { Epg.load(applicationContext, prefs, loaded.entries, force) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        } ?: return null

        if (autoStart && !autoStarted) {
            autoStarted = true
            prefs.lastChannel?.let { last ->
                val list = Channels.process(d, prefs).entries.distinctBy { it.id }
                val idx = list.indexOfFirst { it.id == last.id }
                if (idx >= 0) Playback.playLive(this, api, list, idx) else Playback.playLive(this, api, listOf(last), 0)
            }
        }
        maybeAutoCheck()
        return d
    }

    private fun showSection(s: Section, force: Boolean = false) {
        section = s
        selectedCategory = ALL
        tabs.forEach { (key, v) -> v.isSelected = key == s }
        sectionTitle.text = when (s) {
            Section.HOME -> "Startseite"
            Section.LIVE -> "Sender"
            Section.MOVIES -> "Filme"
            Section.SERIES -> "Serien"
            Section.FAVORITES -> "Mein Inhalt"
        }
        val tvLiveNow = tv && liveTv != null && s == Section.LIVE
        categoryList.visibility = if (s == Section.HOME || tvLiveNow) View.GONE else View.VISIBLE
        liveTv?.visibility = if (tvLiveNow) View.VISIBLE else View.GONE
        if (!tvLiveNow) stopPreview()
        btnCheck.visibility = if (s == Section.LIVE) View.VISIBLE else View.GONE
        btnSort.visibility = if (s == Section.MOVIES || s == Section.SERIES) View.VISIBLE else View.GONE
        updateSortButton()
        // Auf dem TV ist Tippen mühsam: dort über 🔍 (eigene Suche) statt Suchfeld
        search.visibility = if (s == Section.HOME || tv) View.GONE else View.VISIBLE
        homeList.visibility = if (s == Section.HOME) View.VISIBLE else View.GONE
        browse.visibility = if (s == Section.HOME || tvLiveNow) View.GONE else View.VISIBLE
        loadJob?.cancel()

        when (s) {
            Section.HOME -> buildHome(force)
            Section.FAVORITES -> {
                val favs = prefs.favorites()
                val groups = listOf(
                    Category(ALL, "Alle Favoriten"),
                    Category(CONTINUE, "⏯ Weiterschauen"),
                    Category(EntryType.LIVE.name, "Sender"),
                    Category(EntryType.MOVIE.name, "Filme"),
                    Category(EntryType.SERIES.name, "Serien")
                )
                data = Repo.SectionData(groups, favs)
                categoryAdapter.submit(groups, ALL)
                progress.visibility = View.GONE
                updateEntries()
                if (favs.isEmpty()) status.text = "Noch keine Favoriten. Lange auf OK drücken / lange tippen → „Zu Favoriten hinzufügen“."
            }
            else -> loadBrowse(s, force)
        }
    }

    private fun loadBrowse(s: Section, force: Boolean) {
        data = null
        categoryAdapter.submit(emptyList(), null)
        entryAdapter.submit(emptyList())
        progress.visibility = View.VISIBLE
        status.text = "Lade deutsche Inhalte …"
        loadJob = lifecycleScope.launch {
            try {
                val d = if (s == Section.LIVE) {
                    ensureLive(force) ?: throw java.io.IOException("Senderliste nicht erreichbar")
                } else {
                    withoutHiddenCategories(s, Repo.load(applicationContext, api, prefs, s, force))
                }
                if (section != s) return@launch
                if (s == Section.LIVE) {
                    applyLive(d, keepCategory = false)
                } else {
                    data = d
                    categoryAdapter.submit(listOf(Category(ALL, "Alle")) + d.categories, ALL)
                    updateEntries()
                }
                if (d.categories.isEmpty()) {
                    status.text = "Keine passenden Kategorien gefunden. Filterbegriffe in den Einstellungen prüfen."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "Fehler beim Laden: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (section == s) progress.visibility = View.GONE
            }
        }
    }

    // ===================== Startseite =====================

    private fun buildHome(force: Boolean) {
        if (force) { heroEntry = null; heroDetails = null }
        renderHome()
        progress.visibility = if (homeAdapter.itemCount == 0) View.VISIBLE else View.GONE
        status.text = "Startseite wird geladen …"
        loadJob = lifecycleScope.launch {
            try {
                ensureLive(force)
                renderHome()
                val movies = runCatching { Repo.load(applicationContext, api, prefs, Section.MOVIES, force) }.getOrNull()
                renderHome()
                runCatching { Repo.load(applicationContext, api, prefs, Section.SERIES, force) }
                renderHome()
                if (heroEntry == null && movies != null) {
                    val candidates = movies.entries.filter { !it.icon.isNullOrBlank() }.distinctBy { it.id }
                    val pick = candidates.sortedByDescending { it.added }.take(10).randomOrNull()
                    if (pick != null) {
                        heroEntry = pick
                        heroDetails = runCatching { api.vodInfo(pick.id) }.getOrNull()
                        renderHome()
                    }
                }
            } finally {
                if (section == Section.HOME) {
                    progress.visibility = View.GONE
                    showStatus()
                }
            }
        }
    }

    private fun renderHome() {
        if (section != Section.HOME) return
        val rows = mutableListOf<HomeItem>()
        heroEntry?.let { rows += HomeItem.Hero(it, heroDetails) }

        val cont = prefs.continueList().take(25).map { r ->
            r.entry.copy(name = r.label, icon = r.entry.icon ?: r.cover)
        }
        if (cont.isNotEmpty()) rows += HomeItem.Row("continue", "⏯ Weiterschauen", cont)

        val favs = prefs.favorites()
        val favLive = favs.filter { it.type == EntryType.LIVE }
        if (favLive.isNotEmpty()) rows += HomeItem.Row("favlive", "★ Lieblingssender", favLive)

        rawLive?.let { raw ->
            val live = Channels.process(raw, prefs).entries.distinctBy { it.id }
            val withEpg = live.filter { Epg.nowNext(it).first != null }
            val list = (if (withEpg.size >= 10) withEpg else live).take(40)
            if (list.isNotEmpty()) rows += HomeItem.Row("live", "📺 Läuft gerade", list)
        }
        Repo.peek(Section.MOVIES)?.let { withoutHiddenCategories(Section.MOVIES, it) }?.let { m ->
            val newest = m.entries.distinctBy { it.id }.sortedByDescending { it.added }.take(40)
            if (newest.isNotEmpty()) rows += HomeItem.Row("newmovies", "🆕 Neue Filme", newest)
        }
        Repo.peek(Section.SERIES)?.let { withoutHiddenCategories(Section.SERIES, it) }?.let { m ->
            val newest = m.entries.distinctBy { it.id }.sortedByDescending { it.added }.take(40)
            if (newest.isNotEmpty()) rows += HomeItem.Row("newseries", "🆕 Neue Serien", newest)
        }
        val favVod = favs.filter { it.type == EntryType.MOVIE || it.type == EntryType.SERIES }
        if (favVod.isNotEmpty()) rows += HomeItem.Row("favvod", "★ Meine Filme & Serien", favVod)

        homeAdapter.submit(rows)
        if (rows.isNotEmpty()) progress.visibility = View.GONE
        // TV: Fokus direkt auf den ersten Inhalt statt auf Knöpfe
        if (!firstFocusDone && rows.isNotEmpty()) {
            firstFocusDone = true
            homeList.post { homeList.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private fun onHomeClick(e: Entry, row: List<Entry>, rowId: String) {
        when (e.type) {
            EntryType.LIVE -> Playback.playLive(this, api, row, row.indexOfFirst { it.key == e.key }.coerceAtLeast(0))
            EntryType.MOVIE -> if (rowId == "continue") Playback.playMovie(this, api, prefs, e) else openDetails(e)
            EntryType.EPISODE -> continueEpisode(e)
            EntryType.SERIES -> openSeries(e)
        }
    }

    // ===================== Live =====================

    /** Live-Liste filtern (tote Sender, Duplikate) und anzeigen. */
    private fun applyLive(raw: Repo.SectionData, keepCategory: Boolean) {
        if (section != Section.LIVE) return
        val d = Channels.process(raw, prefs)
        data = d
        val cats = listOf(Category(ALL, "Alle Sender"), Category(LIVE_FAV, "★ Favoriten")) + d.categories
        if (!keepCategory || cats.none { it.id == selectedCategory }) selectedCategory = ALL
        categoryAdapter.submit(cats, selectedCategory)
        if (::liveCatAdapter.isInitialized) liveCatAdapter.submit(cats, selectedCategory)
        updateEntries(scrollTop = !keepCategory)
    }

    private fun updateEntries(scrollTop: Boolean = true) {
        val d = data ?: return
        val q = XtreamApi.norm(search.text.toString())
        var list = d.entries
        if (q.isNotEmpty()) {
            list = list.filter { XtreamApi.norm(it.name).contains(q) }
        } else if (section == Section.LIVE && selectedCategory == LIVE_FAV) {
            val byId = list.associateBy { it.id }
            list = prefs.favorites().filter { it.type == EntryType.LIVE }.map { f -> byId[f.id] ?: f }
        } else if (section == Section.FAVORITES && selectedCategory == CONTINUE) {
            list = prefs.continueList().map { r -> r.entry.copy(name = r.label, icon = r.entry.icon ?: r.cover) }
        } else if (selectedCategory != ALL) {
            list = if (section == Section.FAVORITES) {
                list.filter { it.type.name == selectedCategory }
            } else {
                list.filter { it.categoryId == selectedCategory }
            }
        }
        if (selectedCategory == ALL || q.isNotEmpty()) list = list.distinctBy { it.key }
        list = applyListFilter(list)
        if (tvLive()) {
            liveRowAdapter.submit(list)
            if (scrollTop) liveChannels?.scrollToPosition(0)
        } else {
            entryAdapter.submit(list)
            if (scrollTop) entryGrid.scrollToPosition(0)
        }
        lastCount = "${list.size} Einträge"
        if (section == Section.MOVIES || section == Section.SERIES) {
            val f = filterFor(section)
            val parts = mutableListOf(SORTS[f.sort])
            if (f.yearIdx > 0) parts += YEARS[f.yearIdx].first
            if (f.ratingIdx > 0) parts += RATINGS[f.ratingIdx].first
            f.genre?.let { parts += it }
            lastCount += " · " + parts.joinToString(", ")
        }
        if (section == Section.LIVE) {
            val raw = rawLive?.entries?.distinctBy { it.id }?.size ?: 0
            val shown = d.entries.distinctBy { it.id }.size
            if (raw > shown) lastCount += " (${raw - shown} ausgeblendet)"
            lastCount += " · Zahlentasten = Sendernummer"
        }
        if (checkJob?.isActive != true || checkIsAuto && section != Section.LIVE) showStatus()
    }

    private fun showStatus() {
        val parts = when (section) {
            Section.HOME -> listOf("Profil: ${prefs.currentProfile.name}", Epg.status)
            Section.LIVE -> listOf(lastCount, Epg.status)
            else -> listOf(lastCount)
        }
        status.text = parts.filter { it.isNotBlank() }.joinToString(" · ")
    }

    // ===================== Öffnen / Abspielen =====================

    private fun openEntry(e: Entry, position: Int) {
        when (e.type) {
            EntryType.LIVE -> {
                stopPreview()
                val lives = currentLives()
                Playback.playLive(this, api, lives, lives.indexOfFirst { it.key == e.key }.coerceAtLeast(0))
            }
            EntryType.MOVIE -> openDetails(e)
            EntryType.SERIES -> openSeries(e)
            EntryType.EPISODE -> continueEpisode(e)
        }
    }

    private fun openDetails(e: Entry) {
        when (e.type) {
            EntryType.MOVIE -> startActivity(Intent(this, DetailActivity::class.java)
                .putExtra(DetailActivity.EXTRA_ENTRY, e.toJson().toString()))
            EntryType.SERIES -> openSeries(e)
            else -> openEntry(e, 0)
        }
    }

    private fun openSeries(e: Entry, playEpisodeId: String? = null) {
        startActivity(Intent(this, SeriesActivity::class.java)
            .putExtra(SeriesActivity.EXTRA_ENTRY, e.toJson().toString())
            .apply { if (playEpisodeId != null) putExtra(SeriesActivity.EXTRA_PLAY_EPISODE, playEpisodeId) })
    }

    /** Angefangene Folge: Serie öffnen und dort direkt weiterspielen (mit allen folgenden Folgen). */
    private fun continueEpisode(e: Entry) {
        val sid = e.seriesId ?: return
        val r = prefs.resumeFor(e)
        val series = Entry(EntryType.SERIES, sid, r?.seriesName ?: "Serie", r?.cover, "", null)
        openSeries(series, e.id)
    }

    /** Lange drücken: Menü mit allen passenden Aktionen. */
    private fun onLongPress(e: Entry) {
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        val isFav = prefs.isFavorite(e)
        when (e.type) {
            EntryType.LIVE -> {
                acts += "▶ Live ansehen" to {
                    stopPreview()
                    val list = if (section == Section.HOME) listOf(e) else currentLives()
                    Playback.playLive(this, api, list, list.indexOfFirst { it.key == e.key }.coerceAtLeast(0))
                }
                val label = if (e.archiveDays > 0) "📅 Programm & Archiv (${e.archiveDays} Tage)" else "📅 Programm"
                acts += label to {
                    startActivity(Intent(this, EpgActivity::class.java).putExtra(EpgActivity.EXTRA_ENTRY, e.toJson().toString()))
                }
                acts += "🚫 Sender ausblenden" to {
                    prefs.hideChannel(Channels.groupKey(e), e.name)
                    Toast.makeText(this, "„${e.name}“ ausgeblendet – wieder einblenden unter ⚙", Toast.LENGTH_LONG).show()
                    if (section == Section.LIVE) rawLive?.let { applyLive(it, keepCategory = true) } else refreshAfterChange()
                }
            }
            EntryType.MOVIE -> {
                val r = prefs.resumeFor(e)
                acts += "ℹ Details" to { openDetails(e) }
                acts += (if (r != null && !r.done && r.pos > 0) "⏯ Fortsetzen (${Playback.formatPos(r.pos)})" else "▶ Abspielen") to {
                    Playback.playMovie(this, api, prefs, e)
                }
                if (r != null) acts += "↺ Fortschritt löschen" to { prefs.setWatched(e, false); refreshAfterChange() }
                if (r == null || !r.done) acts += "✓ Als gesehen markieren" to { prefs.setWatched(e, true); refreshAfterChange() }
            }
            EntryType.SERIES -> acts += "ℹ Details & Folgen" to { openSeries(e) }
            EntryType.EPISODE -> {
                acts += "⏯ Weiterschauen" to { continueEpisode(e) }
                acts += "✕ Aus „Weiterschauen“ entfernen" to { prefs.setWatched(e, false); refreshAfterChange() }
            }
        }
        if (e.type != EntryType.EPISODE) {
            acts += (if (isFav) "★ Aus Favoriten entfernen" else "☆ Zu Favoriten hinzufügen") to { toggleFavorite(e) }
        }
        if (isFav) {
            acts += "⬆ In den Favoriten nach vorne" to { prefs.moveFavorite(e, -1); refreshAfterChange() }
            acts += "⬇ In den Favoriten nach hinten" to { prefs.moveFavorite(e, +1); refreshAfterChange() }
        }
        AlertDialog.Builder(this)
            .setTitle(e.name)
            .setItems(acts.map { it.first }.toTypedArray()) { _, which -> acts[which].second() }
            .show()
    }

    private fun refreshAfterChange() {
        when (section) {
            Section.HOME -> renderHome()
            Section.FAVORITES -> {
                data = Repo.SectionData(data?.categories ?: emptyList(), prefs.favorites())
                updateEntries(scrollTop = false)
            }
            else -> {
                entryAdapter.refreshFavorites()
                if (tvLive()) liveRowAdapter.refresh()
            }
        }
    }

    private fun toggleFavorite(e: Entry) {
        if (e.type == EntryType.EPISODE) return
        val nowFav = prefs.toggleFavorite(e)
        Toast.makeText(this,
            if (nowFav) "„${e.name}“ zu Favoriten hinzugefügt" else "„${e.name}“ aus Favoriten entfernt",
            Toast.LENGTH_SHORT).show()
        refreshAfterChange()
    }

    // ===================== Zahlentasten =====================

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            startActivity(Intent(this, SearchActivity::class.java)); return true
        }
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 &&
            (section == Section.LIVE || section == Section.FAVORITES)
        ) {
            numberBuffer += (keyCode - KeyEvent.KEYCODE_0).toString()
            status.text = "Sender Nr. $numberBuffer …"
            handler.removeCallbacks(numberRun)
            handler.postDelayed(numberRun, 1300)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun jumpToNumber() {
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        val lives = currentLives()
        if (n != null && n in 1..lives.size) {
            stopPreview()
            Playback.playLive(this, api, lives, n - 1)
        } else {
            status.text = "Keinen Sender mit Nummer $n in dieser Liste"
        }
    }

    // ===================== Kategorien ausblenden =====================

    /** Filme/Serien: ausgeblendete Kategorien und ihre Inhalte entfernen. */
    private fun withoutHiddenCategories(s: Section, d: Repo.SectionData): Repo.SectionData {
        val hidden = prefs.hiddenCategoryIds(s)
        if (hidden.isEmpty()) return d
        return Repo.SectionData(d.categories.filter { it.id !in hidden }, d.entries.filter { it.categoryId !in hidden })
    }

    /** Lange auf eine Kategorie drücken: ausblenden. */
    private fun categoryMenu(c: Category) {
        if (section != Section.LIVE && section != Section.MOVIES && section != Section.SERIES) return
        if (c.id.startsWith("__")) return // "Alle", "Favoriten" usw. lassen sich nicht ausblenden
        val s = section
        AlertDialog.Builder(this)
            .setTitle(c.name)
            .setItems(arrayOf("🚫 Kategorie ausblenden", "Abbrechen")) { _, which ->
                if (which != 0) return@setItems
                prefs.hideCategory(s, c)
                if (selectedCategory == c.id) selectedCategory = ALL
                Toast.makeText(this, "„${c.name}“ ausgeblendet – zurückholen unter ⚙ oder „Senderliste bearbeiten“", Toast.LENGTH_LONG).show()
                if (s == Section.LIVE) rawLive?.let { applyLive(it, keepCategory = true) } else loadBrowse(s, false)
            }.show()
    }

    // ===================== Fernseher: Live-TV mit Vorschau =====================

    private fun selectCategory(id: String) {
        selectedCategory = id
        categoryAdapter.select(id)
        if (::liveCatAdapter.isInitialized) liveCatAdapter.select(id)
        updateEntries()
    }

    private fun currentLives(): List<Entry> =
        if (tvLive()) liveRowAdapter.items else entryAdapter.items.filter { it.type == EntryType.LIVE }

    private fun setupTvLive() {
        val cats = findViewById<RecyclerView>(R.id.liveCats)
        val chans = findViewById<RecyclerView>(R.id.liveChannels)
        liveCats = cats
        liveChannels = chans
        previewView = findViewById(R.id.previewView)
        previewHint = findViewById(R.id.previewHint)

        cats.layoutManager = LinearLayoutManager(this)
        liveCatAdapter = CategoryAdapter(
            onClick = { c -> selectCategory(c.id) },
            onLongClick = { c -> categoryMenu(c) },
            onFocus = { c ->
                // Kategorie nach kurzem Verweilen automatisch auswählen
                catFocusRun?.let { handler.removeCallbacks(it) }
                val r = Runnable { if (selectedCategory != c.id) selectCategory(c.id) }
                catFocusRun = r
                handler.postDelayed(r, 350)
            }
        )
        cats.adapter = liveCatAdapter

        chans.layoutManager = LinearLayoutManager(this)
        liveRowAdapter = LiveRowAdapter(prefs, { e, _ -> openEntry(e, 0) }, ::onLongPress, ::onLiveFocused)
        chans.adapter = liveRowAdapter
        chans.setItemViewCacheSize(20)
    }

    private fun onLiveFocused(e: Entry, pos: Int) {
        focusedLive = e
        focusedLivePos = pos
        showLiveInfo(e, pos)
        handler.removeCallbacks(previewRun)
        if (prefs.tvPreview && checkJob?.isActive != true) handler.postDelayed(previewRun, 900)
    }

    private fun showLiveInfo(e: Entry, pos: Int) {
        val (cur, next) = Epg.nowNext(e)
        findViewById<TextView>(R.id.pvName)?.text = "${pos + 1}  ${e.name}"
        findViewById<TextView>(R.id.pvTime)?.text = cur?.let { "Jetzt · ${EpgActivity.hm(it.start)} – ${EpgActivity.hm(it.stop)}" }
            ?: if (e.archiveDays > 0) "⏪ Archiv: ${e.archiveDays} Tage" else ""
        findViewById<TextView>(R.id.pvTitle)?.text = cur?.title ?: "Kein Programm verfügbar"
        findViewById<TextView>(R.id.pvDesc)?.text = cur?.desc.orEmpty()
        findViewById<TextView>(R.id.pvNext)?.text = next?.let { "Danach · ${EpgActivity.hm(it.start)}  ${it.title}" }.orEmpty()
        findViewById<ProgressBar>(R.id.pvBar)?.let { bar ->
            val now = System.currentTimeMillis()
            if (cur != null && cur.stop > cur.start) {
                bar.visibility = View.VISIBLE
                bar.progress = (((now - cur.start) * 100) / (cur.stop - cur.start)).toInt().coerceIn(0, 100)
            } else bar.visibility = View.INVISIBLE
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun startPreview() {
        val e = focusedLive ?: return
        val pv = previewView ?: return
        if (!tvLive() || PlayerActivity.active || !prefs.tvPreview) return
        if (previewEntry?.id == e.id && preview != null) return
        val p = preview ?: run {
            val http = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setUserAgent(XtreamApi.USER_AGENT)
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(20_000)
            val lc = DefaultLoadControl.Builder().setBufferDurationsMs(8_000, 20_000, 800, 2_000).build()
            ExoPlayer.Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
                .setLoadControl(lc)
                .build().also { pl ->
                    pl.addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_READY) previewHint?.visibility = View.GONE
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            previewHint?.text = "Vorschau nicht verfügbar"
                            previewHint?.visibility = View.VISIBLE
                        }
                    })
                    preview = pl
                    pv.player = pl
                }
        }
        previewHint?.text = "Vorschau lädt …"
        previewHint?.visibility = View.VISIBLE
        p.setMediaItem(MediaItem.fromUri(api.urlFor(e)))
        p.prepare()
        p.playWhenReady = true
        previewEntry = e
        previewActive = true
    }

    /** Vorschau beenden – gibt die (oft einzige) Verbindung frei, z. B. vor dem Vollbild. */
    private fun stopPreview() {
        handler.removeCallbacks(previewRun)
        preview?.release()
        preview = null
        previewView?.player = null
        previewEntry = null
        previewActive = false
        previewHint?.text = "Vorschau"
        previewHint?.visibility = View.VISIBLE
    }

    // ===================== Absturzbericht =====================

    /** Ist die App beim letzten Mal abgestürzt? Dann den Bericht zeigen (zum Abfotografieren/Teilen). */
    private fun showCrashReport() {
        val report = CrashLog.takeLast(this) ?: return
        val tv = TextView(this).apply {
            text = report
            textSize = 11f
            setTextIsSelectable(true)
            setTextColor(androidx.core.content.ContextCompat.getColor(this@MainActivity, R.color.text))
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val scroll = android.widget.ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("Die App ist beim letzten Mal abgestürzt")
            .setMessage("Bitte ein Foto von diesem Bericht machen oder ihn teilen und an Claude schicken.")
            .setView(scroll)
            .setPositiveButton("Teilen") { _, _ ->
                try {
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report),
                        "Absturzbericht teilen"
                    ))
                } catch (e: Exception) {
                    Toast.makeText(this, "Teilen ist auf diesem Gerät nicht möglich – bitte abfotografieren.", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Schließen", null)
            .show()
    }

    // ===================== Seitenmenü =====================

    /** Nächste RecyclerView über einer Ansicht (Raster, Reihe der Startseite, Kategorien). */
    private fun parentRecycler(v: View): RecyclerView? {
        var p: ViewParent? = v.parent
        while (p != null) {
            if (p is RecyclerView) return p
            p = p.parent
        }
        return null
    }

    private fun menuOpen() = ::sideMenu.isInitialized && sideMenu.visibility == View.VISIBLE

    private fun openMenu() {
        menuShade.visibility = View.VISIBLE
        sideMenu.visibility = View.VISIBLE
        sideMenu.translationX = -sideMenu.width.toFloat().coerceAtLeast(300f)
        sideMenu.animate().translationX(0f).setDuration(160).start()
        (tabs[section] ?: tabs[Section.HOME])?.requestFocus()
    }

    private fun closeMenu() {
        if (!menuOpen()) return
        sideMenu.visibility = View.GONE
        menuShade.visibility = View.GONE
        when {
            section == Section.HOME -> homeList.requestFocus()
            tvLive() -> liveChannels?.requestFocus()
            else -> entryGrid.requestFocus()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Fernbedienung: Menü-Taste öffnet/schließt das Seitenmenü
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (menuOpen()) closeMenu() else openMenu()
            return true
        }
        // Ganz links im Inhalt nach links drücken = Menü öffnen (wie bei TV-Apps üblich)
        if (!menuOpen() && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            val cur = currentFocus
            val list = cur?.let { parentRecycler(it) }
            if (cur != null && list != null) {
                val next = cur.focusSearch(View.FOCUS_LEFT)
                if (next == null || parentRecycler(next) !== list) {
                    openMenu(); return true
                }
            }
        }
        // Im Menü nach rechts = Menü schließen
        if (menuOpen() && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            closeMenu(); return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ===================== Profile =====================

    private fun updateProfileButton() {
        btnProfile.text = if (prefs.profiles().size > 1) "👤 ${prefs.currentProfile.name}" else "👤"
        if (::sideMenu.isInitialized) findViewById<TextView>(R.id.menuProfile).text = "👤   Profil: ${prefs.currentProfile.name}"
    }

    private fun profileDialog() {
        val profs = prefs.profiles()
        val cur = prefs.profileId
        val labels = profs.map { (if (it.id == cur) "● " else "○ ") + it.name }.toMutableList()
        labels += "➕ Neues Profil"
        labels += "✎ „${prefs.currentProfile.name}“ umbenennen"
        if (cur != "p1") labels += "🗑 „${prefs.currentProfile.name}“ löschen"
        AlertDialog.Builder(this)
            .setTitle("Profil wählen")
            .setItems(labels.toTypedArray()) { _, w ->
                when {
                    w < profs.size -> switchProfile(profs[w].id)
                    w == profs.size -> askName("Neues Profil", "") { name -> switchProfile(prefs.addProfile(name).id) }
                    w == profs.size + 1 -> askName("Profil umbenennen", prefs.currentProfile.name) {
                        prefs.renameProfile(cur, it); updateProfileButton()
                    }
                    else -> AlertDialog.Builder(this)
                        .setTitle("Profil löschen?")
                        .setMessage("Favoriten und „Weiterschauen“ von „${prefs.currentProfile.name}“ werden gelöscht.")
                        .setPositiveButton("Löschen") { _, _ -> prefs.deleteProfile(cur); switchProfile("p1") }
                        .setNegativeButton("Abbrechen", null)
                        .show()
                }
            }.show()
    }

    private fun askName(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine()
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ -> onOk(input.text.toString().trim()) }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun switchProfile(id: String) {
        prefs.profileId = id
        updateProfileButton()
        Toast.makeText(this, "Profil: ${prefs.currentProfile.name}", Toast.LENGTH_SHORT).show()
        showSection(section)
    }

    // ===================== Senderprüfung =====================

    private fun maybeAutoCheck() {
        // Nur bei Zugängen mit mehreren erlaubten Verbindungen, sonst würde die Prüfung andere Geräte blockieren
        if (!prefs.autoCheck || prefs.maxConn < 2 || checkJob?.isActive == true) return
        if (System.currentTimeMillis() - prefs.lastCheck < 24L * 3600 * 1000) return
        toggleCheck(auto = true)
    }

    /** Senderprüfung starten bzw. abbrechen. */
    private fun toggleCheck(auto: Boolean) {
        stopPreview()
        if (checkJob?.isActive == true) {
            if (auto) return
            checkJob?.cancel()
            btnCheck.text = "✓ Prüfen"
            status.text = "Prüfung abgebrochen."
            return
        }
        val raw = rawLive ?: return
        if (!auto && !checkConfirmed) {
            AlertDialog.Builder(this)
                .setTitle("Sender prüfen?")
                .setMessage("Die Prüfung testet jeden Sender kurz und dauert einige Minuten.\n\n" +
                    "Wichtig: Dein Zugang erlaubt ${prefs.maxConn} gleichzeitige Verbindung(en). " +
                    "Während der Prüfung läuft auf anderen Geräten (z. B. dem TV) eventuell nichts. " +
                    "Lass die App dabei geöffnet – im Hintergrund wird die Prüfung abgebrochen.")
                .setPositiveButton("Prüfen") { _, _ -> checkConfirmed = true; toggleCheck(auto = false) }
                .setNegativeButton("Abbrechen", null)
                .show()
            return
        }
        checkConfirmed = false
        checkIsAuto = auto
        btnCheck.text = "✕ Stopp"
        if (!auto || section == Section.LIVE) status.text = "Prüfe Sender …"
        checkJob = lifecycleScope.launch {
            try {
                val r = Channels.check(api, prefs, raw.entries) { done, total ->
                    runOnUiThread {
                        if (section == Section.LIVE) status.text = "Prüfe Sender $done / $total … (✕ Stopp zum Abbrechen)"
                    }
                }
                btnCheck.text = "✓ Prüfen"
                val msg = when {
                    r.aborted -> "Prüfung abgebrochen: Der Anbieter antwortet nicht eindeutig – wahrscheinlich ist deine Verbindung " +
                        "gerade auf einem anderen Gerät belegt. Bitte später erneut prüfen, wenn nichts anderes läuft."
                    else -> "Prüfung fertig: ${r.ok} funktionieren, ${r.dead} sind sicher tot" +
                        (if (prefs.hideDead) " (ausgeblendet)" else "") +
                        (if (r.unknown > 0) ", ${r.unknown} unklar (bleiben sichtbar)." else ".")
                }
                if (section == Section.LIVE) {
                    applyLive(raw, keepCategory = true)
                    status.text = msg
                } else if (section == Section.HOME) {
                    renderHome()
                }
                if (!auto) Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                btnCheck.text = "✓ Prüfen"
                if (section == Section.LIVE) applyLive(raw, keepCategory = true)
                throw e
            }
        }
    }

    // ===================== Sortieren & Filtern (Filme / Serien) =====================

    private class ListFilter(var sort: Int = 0, var yearIdx: Int = 0, var ratingIdx: Int = 0, var genre: String? = null) {
        val active get() = yearIdx > 0 || ratingIdx > 0 || genre != null
    }

    private val filters = mutableMapOf<Section, ListFilter>()
    private fun filterFor(s: Section) = filters.getOrPut(s) { ListFilter() }

    private fun applyListFilter(list: List<Entry>): List<Entry> {
        if (section != Section.MOVIES && section != Section.SERIES) return list
        val f = filterFor(section)
        var l = list
        if (f.yearIdx > 0) {
            val range = YEARS[f.yearIdx].second
            l = l.filter { it.year in range }
        }
        val minR = RATINGS[f.ratingIdx].second
        if (minR > 0) l = l.filter { it.rating >= minR }
        f.genre?.let { g -> l = l.filter { it.genre?.contains(g, ignoreCase = true) == true } }
        return when (f.sort) {
            1 -> l.sortedBy { it.name.lowercase() }
            2 -> l.sortedWith(compareByDescending<Entry> { it.year }.thenByDescending { it.added })
            3 -> l.sortedBy { if (it.year == 0) 9999 else it.year }
            4 -> l.sortedWith(compareByDescending<Entry> { it.rating }.thenByDescending { it.year })
            else -> l.sortedByDescending { it.added }
        }
    }

    private fun updateSortButton() {
        if (!::btnSort.isInitialized) return
        btnSort.text = if (filterFor(section).active) "⇅ Filter ●" else "⇅ Sortieren"
    }

    /** Genres, die der Anbieter mitliefert (häufigste zuerst). */
    private fun genreOptions(): List<String> {
        val d = data ?: return emptyList()
        val counts = HashMap<String, Pair<String, Int>>()
        d.entries.mapNotNull { it.genre }.forEach { g ->
            g.split(',', '/', '|', '&', ';').map { it.trim() }.filter { it.length in 2..30 }.forEach { one ->
                val k = one.lowercase()
                val cur = counts[k]
                counts[k] = Pair(cur?.first ?: one, (cur?.second ?: 0) + 1)
            }
        }
        return counts.values.sortedByDescending { it.second }.take(50).map { it.first }
    }

    private fun sortDialog() {
        val f = filterFor(section)
        val items = arrayOf(
            "⇅ Sortierung: ${SORTS[f.sort]}",
            "📅 Jahr: ${YEARS[f.yearIdx].first}",
            "★ Bewertung: ${RATINGS[f.ratingIdx].first}",
            "🎭 Genre: ${f.genre ?: "Alle"}",
            "↺ Alles zurücksetzen"
        )
        AlertDialog.Builder(this)
            .setTitle("Sortieren & Filtern")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> choose("Sortierung", SORTS, f.sort) { f.sort = it }
                    1 -> choose("Jahr", YEARS.map { it.first }.toTypedArray(), f.yearIdx) { f.yearIdx = it }
                    2 -> choose("Bewertung", RATINGS.map { it.first }.toTypedArray(), f.ratingIdx) { f.ratingIdx = it }
                    3 -> {
                        val g = genreOptions()
                        if (g.isEmpty()) {
                            Toast.makeText(this, "Dein Anbieter liefert hier keine Genres – nutze die Kategorien links.", Toast.LENGTH_LONG).show()
                        } else {
                            choose("Genre", (listOf("Alle") + g).toTypedArray(), g.indexOf(f.genre) + 1) {
                                f.genre = if (it == 0) null else g[it - 1]
                            }
                        }
                    }
                    else -> {
                        filters[section] = ListFilter()
                        updateEntries()
                        updateSortButton()
                    }
                }
            }.show()
    }

    private fun choose(title: String, items: Array<String>, checked: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(items, checked) { d, w ->
                onPick(w)
                d.dismiss()
                updateEntries()
                updateSortButton()
                sortDialog()
            }.show()
    }

    // ===================== Updates =====================

    private fun checkForUpdate() {
        if (!prefs.autoUpdate || !Updater.available) return
        if (System.currentTimeMillis() - prefs.lastUpdateCheck < 6L * 3600 * 1000) return
        lifecycleScope.launch {
            delay(4000)
            prefs.lastUpdateCheck = System.currentTimeMillis()
            val info = Updater.check() ?: return@launch
            if (!isFinishing) Updater.offer(this@MainActivity, lifecycleScope, info)
        }
    }

    companion object {
        private const val ALL = "__all__"
        private const val CONTINUE = "__continue__"
        private const val LIVE_FAV = "__livefav__"

        /** true, solange die TV-Vorschau läuft (Senderprüfung pausiert dann) */
        @Volatile var previewActive = false
        private val SORTS = arrayOf(
            "Neu hinzugefügt", "Titel A–Z", "Jahr: neueste zuerst", "Jahr: älteste zuerst", "Bewertung: beste zuerst"
        )
        private val YEARS = listOf(
            "Alle Jahre" to 0..9999, "ab 2024" to 2024..9999, "ab 2020" to 2020..9999, "ab 2015" to 2015..9999,
            "ab 2010" to 2010..9999, "ab 2000" to 2000..9999, "1990–1999" to 1990..1999, "vor 1990" to 1..1989
        )
        private val RATINGS = listOf(
            "Alle Bewertungen" to 0.0, "ab ★ 5" to 5.0, "ab ★ 6" to 6.0, "ab ★ 7" to 7.0, "ab ★ 8" to 8.0
        )
    }
}
