package com.iptvde.app

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache

/** App-weite Einstellungen: schneller Bild-Zwischenspeicher für Senderlogos und Cover. */
class IptvApp : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Prefs(this).migrate()
    }

    /** Wenig Arbeitsspeicher (typisch für günstige TV-Boxen)? */
    private fun lowMemoryDevice(): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return false
        return am.isLowRamDevice || am.memoryClass <= 192
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .crossfade(false)                 // keine Überblend-Animation: spart Leistung auf TV-Boxen
        .allowRgb565(true)                // halber Speicher pro Bild
        .respectCacheHeaders(false)       // Logos dauerhaft zwischenspeichern, egal was der Server sagt
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (lowMemoryDevice()) 0.10 else 0.20).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("images"))
                .maxSizeBytes(250L * 1024 * 1024)
                .build()
        }
        .build()
}

/** Läuft die App auf einem Fernseher / einer TV-Box? */
fun Context.isTv(): Boolean {
    val ui = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}
