package com.iptvde.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Anmeldung und Einstellungen in einem Bildschirm. */
class LoginActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var etM3u: EditText
    private lateinit var etServer: EditText
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var etLive: EditText
    private lateinit var etMovies: EditText
    private lateinit var etSeries: EditText
    private lateinit var cbHls: CheckBox
    private lateinit var etEpg: EditText
    private lateinit var cbHideDead: CheckBox
    private lateinit var cbDedupe: CheckBox
    private lateinit var cbAutoCheck: CheckBox
    private lateinit var cbAutoStart: CheckBox
    private lateinit var cbAutoUpdate: CheckBox
    private lateinit var etStrip: EditText
    private lateinit var cbPreview: CheckBox
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        prefs = Prefs(this)

        etM3u = findViewById(R.id.etM3u)
        etServer = findViewById(R.id.etServer)
        etUser = findViewById(R.id.etUser)
        etPass = findViewById(R.id.etPass)
        etLive = findViewById(R.id.etLive)
        etMovies = findViewById(R.id.etMovies)
        etSeries = findViewById(R.id.etSeries)
        cbHls = findViewById(R.id.cbHls)
        etEpg = findViewById(R.id.etEpg)
        cbHideDead = findViewById(R.id.cbHideDead)
        cbDedupe = findViewById(R.id.cbDedupe)
        cbAutoCheck = findViewById(R.id.cbAutoCheck)
        cbAutoStart = findViewById(R.id.cbAutoStart)
        cbAutoUpdate = findViewById(R.id.cbAutoUpdate)
        etStrip = findViewById(R.id.etStrip)
        cbPreview = findViewById(R.id.cbPreview)
        cbPreview.isChecked = prefs.tvPreview
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)

        etServer.setText(prefs.server)
        etUser.setText(prefs.user)
        etPass.setText(prefs.pass)
        etLive.setText(prefs.liveFilter)
        etMovies.setText(prefs.movieFilter)
        etSeries.setText(prefs.seriesFilter)
        cbHls.isChecked = prefs.liveHls
        etEpg.setText(prefs.epgUrl)
        cbHideDead.isChecked = prefs.hideDead
        cbDedupe.isChecked = prefs.dedupe
        cbAutoCheck.isChecked = prefs.autoCheck
        cbAutoStart.isChecked = prefs.autoStartLast
        cbAutoUpdate.isChecked = prefs.autoUpdate
        etStrip.setText(prefs.nameStrip)
        val btnHiddenCats = findViewById<TextView>(R.id.btnHiddenCats)
        fun updateHiddenCatsLabel() {
            btnHiddenCats.text = "Ausgeblendete Kategorien verwalten (${prefs.hiddenCategories().size})"
        }
        updateHiddenCatsLabel()
        btnHiddenCats.setOnClickListener {
            val hidden = prefs.hiddenCategories()
            if (hidden.isEmpty()) {
                status.text = "Keine Kategorien ausgeblendet. Lange auf eine Kategorie drücken → „Kategorie ausblenden“."
                return@setOnClickListener
            }
            val keys = hidden.keys.toList()
            val label = mapOf("LIVE" to "Sender", "MOVIES" to "Filme", "SERIES" to "Serien")
            val names = keys.map { k -> "${hidden[k] ?: k}  (${label[k.substringBefore(":")] ?: ""})" }.toTypedArray()
            val checked = BooleanArray(keys.size) { true }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Haken entfernen = wieder einblenden")
                .setMultiChoiceItems(names, checked) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton("Speichern") { _, _ ->
                    prefs.setHiddenCategories(keys.filterIndexed { i, _ -> checked[i] }.associateWith { hidden[it] ?: it })
                    updateHiddenCatsLabel()
                    status.text = "Gespeichert."
                }
                .setNeutralButton("Alle einblenden") { _, _ ->
                    prefs.setHiddenCategories(emptyMap())
                    updateHiddenCatsLabel()
                    status.text = "Alle Kategorien wieder eingeblendet."
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        }
        val btnHidden = findViewById<TextView>(R.id.btnHidden)
        fun updateHiddenLabel() {
            btnHidden.text = "Ausgeblendete Sender verwalten (${prefs.hiddenChannels().size})"
        }
        updateHiddenLabel()
        btnHidden.setOnClickListener {
            val hidden = prefs.hiddenChannels()
            if (hidden.isEmpty()) {
                status.text = "Keine Sender ausgeblendet. Im Live-TV lange auf einen Sender drücken → „Sender ausblenden“."
                return@setOnClickListener
            }
            val keys = hidden.keys.toList()
            val names = keys.map { hidden[it] ?: it }.toTypedArray()
            val checked = BooleanArray(keys.size) { true }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Haken entfernen = wieder einblenden")
                .setMultiChoiceItems(names, checked) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton("Speichern") { _, _ ->
                    prefs.setHiddenChannels(keys.filterIndexed { i, _ -> checked[i] }.associateWith { hidden[it] ?: it })
                    updateHiddenLabel()
                    status.text = "Gespeichert."
                }
                .setNeutralButton("Alle einblenden") { _, _ ->
                    prefs.setHiddenChannels(emptyMap())
                    updateHiddenLabel()
                    status.text = "Alle Sender wieder eingeblendet."
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        }
        findViewById<TextView>(R.id.versionText).text = "  Version ${BuildConfig.VERSION_NAME}"
        findViewById<View>(R.id.btnUpdate).setOnClickListener {
            if (!Updater.available) {
                status.text = "Update-Suche geht nur mit einer App, die über GitHub gebaut wurde."
                return@setOnClickListener
            }
            status.text = "Suche nach Updates …"
            lifecycleScope.launch {
                val info = Updater.check()
                if (info == null) status.text = "Du hast die neueste Version (${BuildConfig.VERSION_NAME})."
                else {
                    status.text = ""
                    Updater.offer(this@LoginActivity, lifecycleScope, info)
                }
            }
        }

        findViewById<View>(R.id.btnApplyM3u).setOnClickListener { applyM3u() }
        findViewById<View>(R.id.btnSave).setOnClickListener { save() }
        findViewById<View>(R.id.btnBackup).setOnClickListener {
            startActivity(Intent(this, BackupActivity::class.java))
        }
        findViewById<View>(R.id.btnResetCheck).setOnClickListener {
            prefs.deadIds = emptySet()
            prefs.lastCheck = 0L
            status.text = "Senderprüfung zurückgesetzt – alle Sender werden wieder angezeigt."
        }
        findViewById<View>(R.id.btnDefaults).setOnClickListener {
            etLive.setText(Prefs.DEFAULT_LIVE)
            etMovies.setText(Prefs.DEFAULT_MOVIES)
            etSeries.setText(Prefs.DEFAULT_SERIES)
        }
    }

    /** Liest Server, Benutzername und Passwort aus einem M3U-Link (get.php?username=…&password=…). */
    private fun applyM3u(): Boolean {
        val link = etM3u.text.toString().trim()
        if (link.isEmpty()) return false
        return try {
            val uri = Uri.parse(if (link.contains("://")) link else "http://$link")
            val user = uri.getQueryParameter("username")
            val pass = uri.getQueryParameter("password")
            if (user.isNullOrBlank() || pass.isNullOrBlank()) {
                status.text = "Im Link wurden kein Benutzername/Passwort gefunden."
                false
            } else {
                etServer.setText(XtreamApi.normalizeServer(link))
                etUser.setText(user)
                etPass.setText(pass)
                status.text = "Zugangsdaten aus dem Link übernommen."
                true
            }
        } catch (e: Exception) {
            status.text = "Link konnte nicht gelesen werden."
            false
        }
    }

    private fun save() {
        if (etServer.text.isBlank() && etM3u.text.isNotBlank()) applyM3u()

        val server = XtreamApi.normalizeServer(etServer.text.toString())
        val user = etUser.text.toString().trim()
        val pass = etPass.text.toString().trim()
        if (server.isBlank() || user.isBlank() || pass.isBlank()) {
            status.text = "Bitte Server, Benutzername und Passwort ausfüllen (oder M3U-Link einfügen)."
            return
        }
        // Listen nur neu laden, wenn sich Zugang oder Filter geändert haben
        val listsChanged = server != prefs.server || user != prefs.user ||
            etLive.text.toString().trim() != prefs.liveFilter ||
            etMovies.text.toString().trim() != prefs.movieFilter ||
            etSeries.text.toString().trim() != prefs.seriesFilter
        prefs.server = server
        prefs.user = user
        prefs.pass = pass
        prefs.liveFilter = etLive.text.toString().trim()
        prefs.movieFilter = etMovies.text.toString().trim()
        prefs.seriesFilter = etSeries.text.toString().trim()
        prefs.liveHls = cbHls.isChecked
        prefs.hideDead = cbHideDead.isChecked
        prefs.dedupe = cbDedupe.isChecked
        prefs.autoCheck = cbAutoCheck.isChecked
        prefs.autoStartLast = cbAutoStart.isChecked
        prefs.autoUpdate = cbAutoUpdate.isChecked
        prefs.tvPreview = cbPreview.isChecked
        val strip = etStrip.text.toString().trim()
        if (strip != prefs.nameStrip) {
            prefs.nameStrip = strip
            Repo.clearMemory()
        }
        val epg = etEpg.text.toString().trim()
        if (epg != prefs.epgUrl) {
            prefs.epgUrl = epg
            Epg.reset()
        }
        if (listsChanged) Repo.clear(this)

        progress.visibility = View.VISIBLE
        status.text = "Verbinde mit $server …"
        lifecycleScope.launch {
            val ok = try {
                XtreamApi(prefs).login()
            } catch (e: Exception) {
                status.text = "Verbindung fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
                progress.visibility = View.GONE
                return@launch
            }
            progress.visibility = View.GONE
            if (ok) {
                startActivity(Intent(this@LoginActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                finish()
            } else {
                status.text = "Anmeldung abgelehnt – Benutzername oder Passwort prüfen."
            }
        }
    }
}
