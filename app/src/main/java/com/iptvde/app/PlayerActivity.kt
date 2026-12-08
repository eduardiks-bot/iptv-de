package com.iptvde.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var info: TextView
    private lateinit var panel: View
    private lateinit var panelList: RecyclerView
    private lateinit var btnPanel: TextView
    private lateinit var panelAdapter: ChannelPanelAdapter

    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable { info.visibility = View.GONE }
    private val saveTick = object : Runnable {
        override fun run() {
            saveProgress()
            handler.postDelayed(this, 10_000)
        }
    }
    private val numberRun = Runnable { applyNumber() }
    private var numberBuffer = ""

    private var retries = 0
    private var triedAlt = false
    private var resumeIndex = 0
    private var resumePosition = -1L
    private var lastIndex = 0

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = hidePanel()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        prefs = Prefs(this)
        playerView = findViewById(R.id.playerView)
        info = findViewById(R.id.info)
        panel = findViewById(R.id.panel)
        panelList = findViewById(R.id.panelList)
        btnPanel = findViewById(R.id.btnPanel)
        resumeIndex = PlayerQueue.index
        lastIndex = resumeIndex
        onBackPressedDispatcher.addCallback(this, backCallback)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, playerView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (PlayerQueue.items.isEmpty()) {
            finish(); return
        }

        // Senderliste (nur Live)
        panelList.layoutManager = LinearLayoutManager(this)
        panelAdapter = ChannelPanelAdapter { i -> hidePanel(); zapTo(i) }
        panelList.adapter = panelAdapter
        btnPanel.setOnClickListener { showPanel() }
        if (PlayerQueue.isLive && PlayerQueue.items.size > 1) {
            playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                btnPanel.visibility = if (visibility == View.VISIBLE && !panelVisible()) View.VISIBLE else View.GONE
            })
        }
    }

    override fun onStart() {
        super.onStart()
        active = true
        initPlayer()
    }

    override fun onStop() {
        saveProgress()
        super.onStop()
        releasePlayer()
        active = false
    }

    private fun currentItem(): PlayItem? = player?.let { PlayerQueue.items.getOrNull(it.currentMediaItemIndex) }

    private fun initPlayer() {
        if (player != null || PlayerQueue.items.isEmpty()) return
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(XtreamApi.USER_AGENT)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .build()
        player = p
        playerView.player = p
        playerView.keepScreenOn = true

        val items = PlayerQueue.items.map {
            MediaItem.Builder()
                .setUri(it.url)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(it.title).build())
                .build()
        }
        val startPos = when {
            PlayerQueue.isLive -> 0L
            resumePosition >= 0 -> resumePosition
            else -> PlayerQueue.items.getOrNull(resumeIndex)?.startMs ?: 0L
        }
        p.setMediaItems(items, resumeIndex, startPos)
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                retries = 0
                triedAlt = false
                val idx = p.currentMediaItemIndex
                // Automatisch zur nächsten Folge gewechselt -> vorherige als gesehen markieren
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && idx != lastIndex) {
                    PlayerQueue.items.getOrNull(lastIndex)?.let { prefs.markDone(it) }
                }
                lastIndex = idx
                rememberChannel()
                showInfo(mediaItem?.mediaMetadata?.title?.toString() ?: "")
                if (panelVisible()) panelAdapter.setCurrent(idx)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) retries = 0
                if (state == Player.STATE_ENDED) currentItem()?.let { prefs.markDone(it) }
            }

            override fun onPlayerError(error: PlaybackException) {
                val pl = player ?: return
                // Archiv: zweites Adressformat versuchen (/streaming/timeshift.php)
                val curUrl = pl.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()
                val alt = altTimeshiftUrl(curUrl)
                if (!PlayerQueue.isLive && alt != null && !triedAlt) {
                    triedAlt = true
                    val title = pl.currentMediaItem?.mediaMetadata?.title
                    pl.setMediaItem(
                        MediaItem.Builder().setUri(alt)
                            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build()
                    )
                    pl.prepare(); pl.play()
                    return
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW || retries < 2) {
                    retries++
                    showInfo("Verbindung wird neu aufgebaut …")
                    handler.postDelayed({
                        player?.let {
                            if (PlayerQueue.isLive) it.seekToDefaultPosition()
                            it.prepare()
                            it.play()
                        }
                    }, 1500)
                } else {
                    showInfo("Wiedergabe nicht möglich (${error.errorCodeName}).\n" +
                        if (PlayerQueue.isLive) "Hoch/Runter oder ◀ ▶ für andere Sender." else "Zurück zum Menü.", 8000)
                }
                pl.playWhenReady = true
            }
        })
        p.prepare()
        p.playWhenReady = true
        rememberChannel()
        val first = PlayerQueue.items.getOrNull(resumeIndex)
        if (!PlayerQueue.isLive && startPos > 5_000) {
            showInfo("${first?.title ?: ""}\nFortgesetzt bei ${Playback.formatPos(startPos)}", 4500)
        } else {
            showInfo(first?.title ?: "")
        }
        if (!PlayerQueue.isLive) handler.postDelayed(saveTick, 10_000)
    }

    private fun releasePlayer() {
        player?.let {
            resumeIndex = it.currentMediaItemIndex
            resumePosition = if (PlayerQueue.isLive) 0L else it.currentPosition
            it.release()
        }
        player = null
        handler.removeCallbacksAndMessages(null)
    }

    /** Wiedergabestand für "Weiterschauen" speichern. */
    private fun saveProgress() {
        if (PlayerQueue.isLive) return
        val p = player ?: return
        val item = currentItem() ?: return
        val dur = p.duration
        if (dur > 0) prefs.saveResume(item, p.currentPosition, dur)
    }

    private fun rememberChannel() {
        if (PlayerQueue.isLive) currentItem()?.entry?.let { prefs.lastChannel = it }
    }

    private fun showInfo(text: String, ms: Long = 4000) {
        if (text.isBlank()) return
        val p = player
        val isStatus = text.startsWith("Verbindung") || text.startsWith("Wiedergabe") || text.startsWith("Sender Nr")
        var full = text
        if (!isStatus && PlayerQueue.isLive && p != null) {
            val idx = p.currentMediaItemIndex
            if (PlayerQueue.items.size > 1) full = "${idx + 1}  $text"
            PlayerQueue.items.getOrNull(idx)?.entry?.let { e ->
                val (cur, next) = Epg.nowNext(e)
                cur?.let { full += "\nJetzt: ${EpgActivity.hm(it.start)}–${EpgActivity.hm(it.stop)}  ${it.title}" }
                next?.let { full += "\nDanach: ${EpgActivity.hm(it.start)}  ${it.title}" }
            }
        }
        info.text = full
        info.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, ms)
    }

    // ===================== Fernbedienung =====================

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val p = player
        if (p != null && PlayerQueue.isLive && event.action == KeyEvent.ACTION_DOWN) {
            val code = event.keyCode
            // Zahlen: direkt zu Sendernummer
            if (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 && PlayerQueue.items.size > 1) {
                numberBuffer += (code - KeyEvent.KEYCODE_0).toString()
                showInfo("Sender Nr. $numberBuffer", 1500)
                handler.removeCallbacks(numberRun)
                handler.postDelayed(numberRun, 1300)
                return true
            }
            if (!panelVisible() && !playerView.isControllerFullyVisible) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { zap(+1); return true }
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { zap(-1); return true }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MENU -> {
                        if (PlayerQueue.items.size > 1) { showPanel(); return true }
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        showInfo(PlayerQueue.items.getOrNull(p.currentMediaItemIndex)?.title ?: "", 5000)
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun applyNumber() {
        val n = numberBuffer.toIntOrNull()
        numberBuffer = ""
        if (n != null && n in 1..PlayerQueue.items.size) zapTo(n - 1)
        else showInfo("Keinen Sender mit Nummer $n", 2000)
    }

    private fun zap(step: Int) {
        val p = player ?: return
        val n = p.mediaItemCount
        if (n <= 1) return
        zapTo(((p.currentMediaItemIndex + step) % n + n) % n)
    }

    private fun zapTo(index: Int) {
        val p = player ?: return
        if (index !in 0 until p.mediaItemCount) return
        retries = 0
        p.seekToDefaultPosition(index)
        p.prepare()
        p.play()
    }

    // ===================== Senderliste =====================

    private fun panelVisible() = ::panel.isInitialized && panel.visibility == View.VISIBLE

    private fun showPanel() {
        val p = player ?: return
        playerView.hideController()
        btnPanel.visibility = View.GONE
        panelAdapter.submit(PlayerQueue.items, p.currentMediaItemIndex)
        panel.visibility = View.VISIBLE
        backCallback.isEnabled = true
        val idx = p.currentMediaItemIndex
        (panelList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx, panelList.height / 3)
        panelList.post { panelList.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() }
    }

    private fun hidePanel() {
        panel.visibility = View.GONE
        backCallback.isEnabled = false
        playerView.requestFocus()
    }

    /** /timeshift/u/p/dauer/start/id.ts  ->  /streaming/timeshift.php?username=…&password=…&stream=…&start=…&duration=… */
    private fun altTimeshiftUrl(url: String): String? {
        val m = Regex("^(https?://[^/]+)/timeshift/([^/]+)/([^/]+)/(\\d+)/([^/]+)/(\\d+)\\.\\w+$").find(url) ?: return null
        val (base, u, p, dur, start, id) = m.destructured
        return "$base/streaming/timeshift.php?username=$u&password=$p&stream=$id&start=$start&duration=$dur"
    }

    companion object {
        /** true, solange der Player sichtbar ist (Senderprüfung pausiert dann). */
        @Volatile var active = false
    }
}

/** Senderliste im Player: Nummer, Name, laufende Sendung. */
class ChannelPanelAdapter(private val onPick: (Int) -> Unit) : RecyclerView.Adapter<ChannelPanelAdapter.VH>() {

    private var items: List<PlayItem> = emptyList()
    private var current = -1

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val num: TextView = v.findViewById(R.id.num)
        val name: TextView = v.findViewById(R.id.name)
        val now: TextView = v.findViewById(R.id.now)
    }

    fun submit(list: List<PlayItem>, cur: Int) {
        items = list
        current = cur
        notifyDataSetChanged()
    }

    fun setCurrent(cur: Int) {
        current = cur
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel_row, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val it = items[position]
        h.num.text = (position + 1).toString()
        h.name.text = it.title
        val cur = it.entry?.let { e -> Epg.nowNext(e).first }
        h.now.text = cur?.let { p -> "${EpgActivity.hm(p.start)} ${p.title}" }.orEmpty()
        h.now.visibility = if (cur == null) View.GONE else View.VISIBLE
        h.itemView.isSelected = position == current
        h.itemView.setOnClickListener { onPick(h.bindingAdapterPosition) }
    }

    override fun getItemCount() = items.size
}
