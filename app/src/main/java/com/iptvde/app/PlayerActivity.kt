package com.iptvde.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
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

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var info: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable { info.visibility = View.GONE }
    private var retries = 0
    private var triedAlt = false
    private var resumeIndex = 0
    private var resumePosition = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.playerView)
        info = findViewById(R.id.info)
        resumeIndex = PlayerQueue.index

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, playerView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (PlayerQueue.items.isEmpty()) finish()
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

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
        p.setMediaItems(items, resumeIndex, if (PlayerQueue.isLive) 0L else resumePosition)
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                retries = 0
                showInfo(mediaItem?.mediaMetadata?.title?.toString() ?: "")
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) retries = 0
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
                        if (PlayerQueue.isLive) "Hoch/Runter für anderen Sender." else "Zurück zum Menü.", 8000)
                }
                pl.playWhenReady = true
            }
        })
        p.prepare()
        p.playWhenReady = true
        showInfo(PlayerQueue.items.getOrNull(resumeIndex)?.title ?: "")
    }

    private fun releasePlayer() {
        player?.let {
            resumeIndex = it.currentMediaItemIndex
            resumePosition = it.currentPosition
            it.release()
        }
        player = null
        handler.removeCallbacksAndMessages(null)
    }

    private fun showInfo(text: String, ms: Long = 3500) {
        if (text.isBlank()) return
        val p = player
        val prefix = if (PlayerQueue.isLive && p != null && PlayerQueue.items.size > 1)
            "${p.currentMediaItemIndex + 1}/${PlayerQueue.items.size}  " else ""
        val isStatus = text.startsWith("Verbindung") || text.startsWith("Wiedergabe")
        var full = if (isStatus) text else prefix + text
        if (!isStatus && PlayerQueue.isLive && p != null) {
            PlayerQueue.items.getOrNull(p.currentMediaItemIndex)?.entry?.let { e ->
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

    /** /timeshift/u/p/dauer/start/id.ts  ->  /streaming/timeshift.php?username=…&password=…&stream=…&start=…&duration=… */
    private fun altTimeshiftUrl(url: String): String? {
        val m = Regex("^(https?://[^/]+)/timeshift/([^/]+)/([^/]+)/(\\d+)/([^/]+)/(\\d+)\\.\\w+$").find(url) ?: return null
        val (base, u, p, dur, start, id) = m.destructured
        return "$base/streaming/timeshift.php?username=$u&password=$p&stream=$id&start=$start&duration=$dur"
    }

    /** Senderwechsel mit Hoch/Runter bzw. Kanal +/− (wenn die Steuerleiste ausgeblendet ist). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val p = player
        if (p != null && PlayerQueue.isLive && event.action == KeyEvent.ACTION_DOWN &&
            !playerView.isControllerFullyVisible
        ) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    zap(+1); return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    zap(-1); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun zap(step: Int) {
        val p = player ?: return
        val n = p.mediaItemCount
        if (n <= 1) return
        val next = ((p.currentMediaItemIndex + step) % n + n) % n
        retries = 0
        p.seekToDefaultPosition(next)
        p.prepare()
        p.play()
    }
}
