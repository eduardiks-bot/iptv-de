package com.iptvde.app

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Merkt sich einen Absturz in einer Datei. Beim nächsten Start zeigt die App den Bericht an,
 * damit man ihn abfotografieren oder teilen kann.
 */
object CrashLog {

    private fun file(context: Context) = File(context.filesDir, "last_crash.txt")

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val text = buildString {
                    append("Zeit: ").append(SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.GERMANY).format(Date())).append('\n')
                    append("Version: ").append(BuildConfig.VERSION_NAME).append('\n')
                    append("Gerät: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                        .append(" · Android ").append(Build.VERSION.RELEASE)
                        .append(if (app.isTv()) " · TV" else "").append('\n')
                    append("Thread: ").append(thread.name).append('\n')
                    append('\n')
                    append(sw.toString().take(12_000))
                }
                file(app).writeText(text)
            } catch (e: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Liefert den letzten Bericht und löscht ihn. */
    fun takeLast(context: Context): String? {
        val f = file(context)
        if (!f.exists()) return null
        return try {
            f.readText().also { f.delete() }
        } catch (e: Exception) {
            null
        }
    }
}
