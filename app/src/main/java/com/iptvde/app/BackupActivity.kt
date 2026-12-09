package com.iptvde.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Einstellungen sichern, wiederherstellen und im WLAN auf ein anderes Gerät übertragen. */
class BackupActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var receiveInfo: TextView
    private lateinit var btnReceive: TextView
    private lateinit var etAddress: EditText
    private lateinit var etCode: EditText
    private lateinit var cbLogin: CheckBox
    private var receiver: Transfer.Receiver? = null

    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) writeBackup(uri)
    }
    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readBackup(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_backup)
        prefs = Prefs(this)
        status = findViewById(R.id.status)
        receiveInfo = findViewById(R.id.receiveInfo)
        btnReceive = findViewById(R.id.btnReceive)
        etAddress = findViewById(R.id.etAddress)
        etCode = findViewById(R.id.etCode)
        cbLogin = findViewById(R.id.cbLogin)

        btnReceive.setOnClickListener { if (receiver == null) startReceiving() else stopReceiving() }
        findViewById<View>(R.id.btnSend).setOnClickListener { send() }
        findViewById<View>(R.id.btnExport).setOnClickListener {
            val name = "IPTV-DE-Sicherung-" + SimpleDateFormat("yyyy-MM-dd", Locale.GERMANY).format(Date()) + ".json"
            try { saveFile.launch(name) } catch (e: Exception) { status.text = "Dateiauswahl ist auf diesem Gerät nicht verfügbar." }
        }
        findViewById<View>(R.id.btnImport).setOnClickListener {
            try { openFile.launch(arrayOf("application/json", "text/*", "*/*")) } catch (e: Exception) { status.text = "Dateiauswahl ist auf diesem Gerät nicht verfügbar." }
        }
        findViewById<View>(R.id.btnShare).setOnClickListener { share() }
        listOf(R.id.btnReceive, R.id.btnSend, R.id.btnExport, R.id.btnImport, R.id.btnShare)
            .forEach { findViewById<View>(it).focusZoom(1.04f) }
        // Am TV aus dem Menü "Vom Handy übernehmen": Empfang sofort starten
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_AUTO_RECEIVE, false)) {
            startReceiving()
            btnReceive.requestFocus()
        }
    }

    companion object {
        const val EXTRA_AUTO_RECEIVE = "auto_receive"
    }

    override fun onDestroy() {
        stopReceiving()
        super.onDestroy()
    }

    // ---------- Empfangen (z. B. auf dem TV) ----------

    private fun startReceiving() {
        val ip = Transfer.localIp()
        if (ip == null) {
            receiveInfo.text = "Keine WLAN-/Netzwerkverbindung gefunden."
            return
        }
        val code = (1000..9999).random().toString()
        val r = Transfer.Receiver(code) { json -> runOnUiThread { confirmImport(json, "von einem anderen Gerät") } }
        try {
            r.start()
        } catch (e: Exception) {
            receiveInfo.text = "Empfang konnte nicht gestartet werden: ${e.message}"
            return
        }
        receiver = r
        val addr = if (r.port == Transfer.PORT) ip else "$ip:${r.port}"
        receiveInfo.text = "Bereit zum Empfangen.\n\nAuf dem anderen Gerät eingeben:\nAdresse:  $addr\nCode:  $code\n\n(Beide Geräte müssen im selben WLAN sein.)"
        btnReceive.text = "■ Empfang beenden"
    }

    private fun stopReceiving() {
        receiver?.stop()
        receiver = null
        if (::btnReceive.isInitialized) {
            btnReceive.text = "📥 Empfang starten"
        }
    }

    // ---------- Senden (z. B. vom Handy) ----------

    private fun send() {
        val addr = etAddress.text.toString().trim()
        val code = etCode.text.toString().trim()
        if (addr.isEmpty() || code.isEmpty()) {
            status.text = "Bitte Adresse und Code vom anderen Gerät eingeben."
            return
        }
        val json = prefs.exportAll(cbLogin.isChecked)
        status.text = "Sende an $addr …"
        lifecycleScope.launch {
            try {
                Transfer.send(addr, code, json)
                status.text = "✓ Gesendet! Auf dem anderen Gerät jetzt „Übernehmen“ bestätigen."
            } catch (e: Exception) {
                status.text = "Senden fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}\nGleiches WLAN? Adresse und Code richtig? Ist der Empfang dort noch aktiv?"
            }
        }
    }

    // ---------- Datei ----------

    private fun writeBackup(uri: Uri) {
        val json = prefs.exportAll(cbLogin.isChecked)
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) } != null }
                    .getOrDefault(false)
            }
            status.text = if (ok) "✓ Sicherung gespeichert." else "Speichern fehlgeschlagen."
        }
    }

    private fun readBackup(uri: Uri) {
        lifecycleScope.launch {
            val json = withContext(Dispatchers.IO) {
                runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            }
            if (json == null) status.text = "Datei konnte nicht gelesen werden."
            else confirmImport(json, "aus der Datei")
        }
    }

    private fun share() {
        val json = prefs.exportAll(cbLogin.isChecked)
        val file = java.io.File(cacheDir, "IPTV-DE-Sicherung.json")
        file.writeText(json)
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(intent, "Sicherung teilen"))
        } catch (e: Exception) {
            status.text = "Teilen ist auf diesem Gerät nicht verfügbar."
        }
    }

    // ---------- Übernehmen ----------

    private fun confirmImport(json: String, source: String) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle("Einstellungen übernehmen?")
            .setMessage("Einstellungen $source empfangen.\n\nProfile, Favoriten, Weiterschauen, ausgeblendete Sender und Einstellungen werden übernommen. Gleichnamige Werte auf diesem Gerät werden überschrieben.")
            .setPositiveButton("Übernehmen") { _, _ -> applyImport(json) }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun applyImport(json: String) {
        prefs.importAll(json)
            .onSuccess { summary ->
                stopReceiving()
                Repo.clear(this)
                Epg.reset()
                AlertDialog.Builder(this)
                    .setTitle("✓ Übernommen")
                    .setMessage("$summary\n\nDie App startet jetzt neu.")
                    .setPositiveButton("OK") { _, _ -> restart() }
                    .setCancelable(false)
                    .show()
            }
            .onFailure { e -> status.text = "Übernehmen fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}" }
    }

    private fun restart() {
        val target = if (prefs.isConfigured) MainActivity::class.java else LoginActivity::class.java
        startActivity(Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }
}
