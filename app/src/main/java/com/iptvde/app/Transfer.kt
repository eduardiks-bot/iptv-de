package com.iptvde.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * Überträgt Einstellungen im selben WLAN von Gerät zu Gerät.
 * Das empfangende Gerät (z. B. TV) zeigt Adresse + Code, das sendende (z. B. Handy) schickt sie hin.
 */
object Transfer {

    const val PORT = 8765

    /** Eigene Adresse im Heimnetz, z. B. 192.168.178.23 */
    fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    } catch (e: Exception) {
        null
    }

    /** Wartet auf eine Sendung. [onReceive] läuft im Hintergrund-Thread. */
    class Receiver(private val code: String, private val onReceive: (String) -> Unit) {
        private var server: ServerSocket? = null
        @Volatile private var running = false
        var port = PORT
            private set

        fun start() {
            val s = try {
                ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) }
            } catch (e: IOException) {
                ServerSocket(0) // Port belegt -> beliebigen freien nehmen
            }
            server = s
            port = s.localPort
            running = true
            thread(isDaemon = true, name = "transfer") {
                while (running) {
                    val client = try {
                        s.accept()
                    } catch (e: Exception) {
                        break
                    }
                    try {
                        handle(client)
                    } catch (e: Exception) {
                    } finally {
                        try { client.close() } catch (e: Exception) {}
                    }
                }
            }
        }

        fun stop() {
            running = false
            try { server?.close() } catch (e: Exception) {}
            server = null
        }

        private fun handle(c: Socket) {
            c.soTimeout = 15_000
            val input = BufferedInputStream(c.getInputStream())
            // Kopfzeilen lesen
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) return
                head.append(b.toChar())
                if (head.length > 16_384) return
            }
            val lines = head.lines()
            val requestLine = lines.firstOrNull().orEmpty()
            val length = lines.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
            val path = requestLine.split(" ").getOrNull(1).orEmpty()
            val givenCode = path.substringAfter("code=", "").substringBefore("&")

            if (!requestLine.startsWith("POST") || givenCode != code) {
                respond(c, 403, "Falscher Code")
                return
            }
            if (length <= 0 || length > 20_000_000) {
                respond(c, 400, "Keine Daten")
                return
            }
            val body = ByteArrayOutputStream(length)
            val buf = ByteArray(16 * 1024)
            var left = length
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size, left))
                if (n < 0) break
                body.write(buf, 0, n)
                left -= n
            }
            respond(c, 200, "OK")
            onReceive(String(body.toByteArray(), Charsets.UTF_8))
        }

        private fun respond(c: Socket, code: Int, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val status = when (code) { 200 -> "OK"; 403 -> "Forbidden"; else -> "Bad Request" }
            val out = c.getOutputStream()
            out.write("HTTP/1.1 $code $status\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(bytes)
            out.flush()
        }
    }

    /** Schickt die Einstellungen an ein anderes Gerät. */
    suspend fun send(address: String, code: String, json: String): Unit = withContext(Dispatchers.IO) {
        var a = address.trim().removePrefix("http://").trimEnd('/')
        if (!a.contains(":")) a = "$a:$PORT"
        val conn = URL("http://$a/import?code=${URLEncoder.encode(code.trim(), "UTF-8")}").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 20_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            val bytes = json.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(bytes) }
            when (conn.responseCode) {
                200 -> Unit
                403 -> throw IOException("Der Code stimmt nicht.")
                else -> throw IOException("Gegenstelle antwortet mit ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }
}
