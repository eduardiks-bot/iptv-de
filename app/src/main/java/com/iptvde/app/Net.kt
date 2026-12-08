package com.iptvde.app

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Net {
    const val USER_AGENT = "IPTV-DE/1.0"

    /**
     * Öffnet eine Verbindung und folgt Weiterleitungen – auch zwischen http und https,
     * was HttpURLConnection von sich aus nicht tut.
     */
    fun open(url: String, connectTimeout: Int = 15_000, readTimeout: Int = 90_000): HttpURLConnection {
        var current = URL(url)
        repeat(6) {
            val conn = current.openConnection() as HttpURLConnection
            conn.connectTimeout = connectTimeout
            conn.readTimeout = readTimeout
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Weiterleitung ohne Ziel")
                current = URL(current, loc)
            } else {
                return conn
            }
        }
        throw IOException("Zu viele Weiterleitungen")
    }

    fun getText(url: String): String {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Server antwortet mit HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
