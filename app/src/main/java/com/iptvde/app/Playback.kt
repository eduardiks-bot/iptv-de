package com.iptvde.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/** Gemeinsame Abspiel-Logik für alle Bildschirme. */
object Playback {

    const val EXTRA_FROM_PLAYER = "from_player"

    /**
     * Startet den Player – oder übergibt die neue Liste an den laufenden Player,
     * statt einen zweiten zu öffnen (z. B. Archiv aus dem Player heraus).
     */
    private fun start(ctx: Context) {
        when {
            ctx is PlayerActivity -> ctx.reloadQueue()
            ctx is Activity && ctx.intent?.getBooleanExtra(EXTRA_FROM_PLAYER, false) == true -> ctx.finish()
            else -> ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
        }
    }

    fun playLive(ctx: Context, api: XtreamApi, lives: List<Entry>, index: Int) {
        val list = lives.filter { it.type == EntryType.LIVE }
        if (list.isEmpty()) return
        // Einzelner Sender, der in der letzten Senderliste vorkommt: diese Liste nehmen (Umschalten bleibt möglich)
        if (list.size == 1) {
            val prev = PlayerQueue.lastLive
            val i = prev.indexOfFirst { it.entry?.id == list[0].id }
            if (i >= 0) {
                PlayerQueue.set(prev, i, isLive = true)
                start(ctx)
                return
            }
        }
        PlayerQueue.set(list.map { PlayItem(it.name, api.urlFor(it), it) }, index, isLive = true)
        start(ctx)
    }

    fun playMovie(ctx: Context, api: XtreamApi, prefs: Prefs, e: Entry, fromStart: Boolean = false) {
        val r = prefs.resumeFor(e)
        val startMs = if (!fromStart && r != null && !r.done) r.pos else 0L
        PlayerQueue.set(
            listOf(PlayItem(e.name, api.urlFor(e), e, resume = true, startMs = startMs, label = e.name, cover = e.icon)),
            0, isLive = false
        )
        start(ctx)
    }

    /** Spielt Folgen ab der gewählten ab – danach automatisch weiter, auch über Staffeln hinweg. */
    fun playEpisodes(
        ctx: Context, api: XtreamApi, prefs: Prefs, episodes: List<Entry>, index: Int,
        seriesName: String, cover: String?, fromStart: Boolean = false
    ) {
        if (index !in episodes.indices) return
        val items = episodes.mapIndexed { i, e ->
            val label = "$seriesName · S${e.categoryId} · ${e.name}"
            val r = if (i == index && !fromStart) prefs.resumeFor(e) else null
            PlayItem(
                label, api.urlFor(e), e, resume = true,
                startMs = if (r != null && !r.done) r.pos else 0L,
                label = label, cover = e.icon ?: cover, seriesName = seriesName
            )
        }
        PlayerQueue.set(items, index, isLive = false)
        start(ctx)
    }

    fun playArchive(ctx: Context, api: XtreamApi, e: Entry, p: Epg.Programme) {
        val title = "⏪ ${p.title} (${EpgActivity.dayHm(p.start)})"
        PlayerQueue.set(listOf(PlayItem(title, api.archiveUrl(e, p.start, p.stop), entry = e)), 0, isLive = false)
        start(ctx)
    }

    fun canPlayArchive(e: Entry, p: Epg.Programme, now: Long = System.currentTimeMillis()): Boolean {
        if (e.archiveDays <= 0 || p.archive == false || p.stop > now && p.start > now) return false
        return p.start >= now - e.archiveDays * 24L * 3600 * 1000
    }

    /** Klick auf eine Sendung: Zukunft = Hinweis, jetzt = live (oder von Anfang), Vergangenheit = Archiv. */
    fun onProgramme(activity: Activity, api: XtreamApi, e: Entry, p: Epg.Programme, playLive: () -> Unit) {
        val now = System.currentTimeMillis()
        when {
            p.start > now -> Toast.makeText(activity, "„${p.title}“ läuft erst um ${EpgActivity.hm(p.start)} Uhr", Toast.LENGTH_SHORT).show()
            p.stop > now -> {
                if (canPlayArchive(e, p, now)) {
                    AlertDialog.Builder(activity)
                        .setTitle(p.title)
                        .setItems(arrayOf("▶ Live ansehen", "⏪ Von Anfang an (Archiv)")) { _, which ->
                            if (which == 0) playLive() else playArchive(activity, api, e, p)
                        }.show()
                } else playLive()
            }
            canPlayArchive(e, p, now) -> playArchive(activity, api, e, p)
            else -> Toast.makeText(activity, "Für diese Sendung gibt es kein Archiv", Toast.LENGTH_SHORT).show()
        }
    }

    /** Text und Fortschritt für Kacheln: laufende Sendung bzw. Wiedergabestand. */
    fun tileInfo(prefs: Prefs, e: Entry): TileInfo? {
        return when (e.type) {
            EntryType.LIVE -> {
                val cur = Epg.nowNext(e).first ?: return null
                val now = System.currentTimeMillis()
                val pct = if (cur.stop > cur.start) (((now - cur.start) * 100) / (cur.stop - cur.start)).toInt() else null
                TileInfo(cur.title, pct?.coerceIn(0, 100), time = "${EpgActivity.hm(cur.start)} – ${EpgActivity.hm(cur.stop)}")
            }
            EntryType.MOVIE, EntryType.EPISODE -> {
                val r = prefs.resumeFor(e)
                when {
                    r != null && r.done -> TileInfo("✓ Gesehen", null, done = true)
                    r != null && r.pos > 0 -> TileInfo("Noch ${formatLeft(r.dur - r.pos)}", r.percent)
                    else -> facts(e)?.let { TileInfo(it) }
                }
            }
            EntryType.SERIES -> facts(e)?.let { TileInfo(it) }
        }
    }

    /** "2023 · ★ 7.4" */
    fun facts(e: Entry): String? {
        val parts = listOfNotNull(
            e.year.takeIf { it > 0 }?.toString(),
            e.rating.takeIf { it > 0 }?.let { "★ " + String.format(java.util.Locale.GERMANY, "%.1f", it) }
        )
        return parts.joinToString(" · ").ifBlank { null }
    }

    fun formatLeft(ms: Long): String {
        val min = (ms / 60_000).coerceAtLeast(1)
        return if (min >= 60) "${min / 60} Std ${min % 60} Min" else "$min Min"
    }

    fun formatPos(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
    }
}
