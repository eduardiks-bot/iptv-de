package com.iptvde.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Prüft auf GitHub, ob eine neuere Version gebaut wurde, lädt sie herunter
 * und öffnet die Android-Installation.
 */
object Updater {

    data class Info(val versionCode: Int, val versionName: String)

    private val base: String?
        get() = BuildConfig.UPDATE_REPO.takeIf { it.isNotBlank() }
            ?.let { "https://github.com/$it/releases/download/latest" }

    val available: Boolean get() = base != null

    suspend fun check(): Info? = withContext(Dispatchers.IO) {
        val b = base ?: return@withContext null
        try {
            val o = JSONObject(Net.getText("$b/version.json"))
            val info = Info(o.optInt("versionCode"), o.optString("versionName"))
            if (info.versionCode > BuildConfig.VERSION_CODE) info else null
        } catch (e: Exception) {
            null
        }
    }

    /** Fragt nach, lädt herunter und startet die Installation. */
    fun offer(activity: Activity, scope: LifecycleCoroutineScope, info: Info) {
        AlertDialog.Builder(activity)
            .setTitle("Update verfügbar")
            .setMessage("Version ${info.versionName} ist da (installiert: ${BuildConfig.VERSION_NAME}).\nJetzt herunterladen und installieren?")
            .setPositiveButton("Installieren") { _, _ -> download(activity, scope) }
            .setNegativeButton("Später", null)
            .show()
    }

    private fun download(activity: Activity, scope: LifecycleCoroutineScope) {
        val b = base ?: return
        Toast.makeText(activity, "Update wird heruntergeladen …", Toast.LENGTH_LONG).show()
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    val dir = activity.getExternalFilesDir(null) ?: activity.cacheDir
                    val f = File(dir, "update.apk")
                    val conn = Net.open("$b/IPTV-DE.apk", connectTimeout = 20_000, readTimeout = 120_000)
                    try {
                        if (conn.responseCode !in 200..299) throw java.io.IOException("HTTP ${conn.responseCode}")
                        conn.inputStream.use { input -> f.outputStream().use { input.copyTo(it, 64 * 1024) } }
                    } finally {
                        conn.disconnect()
                    }
                    f
                } catch (e: Exception) {
                    null
                }
            }
            if (file == null) {
                Toast.makeText(activity, "Download fehlgeschlagen", Toast.LENGTH_LONG).show()
                return@launch
            }
            install(activity, file)
        }
    }

    private fun install(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                activity,
                "Bitte „Unbekannte Apps installieren“ für IPTV DE erlauben und dann das Update erneut starten.",
                Toast.LENGTH_LONG
            ).show()
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                )
            } catch (e: Exception) {
                // Manche TV-Boxen haben diese Einstellungsseite nicht
                try {
                    activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                } catch (e2: Exception) {
                    Toast.makeText(
                        activity,
                        "Bitte in den TV-Einstellungen unter Sicherheit/Apps „Unbekannte Quellen“ für IPTV DE erlauben.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(activity, "Installation konnte nicht gestartet werden", Toast.LENGTH_LONG).show()
        }
    }
}
