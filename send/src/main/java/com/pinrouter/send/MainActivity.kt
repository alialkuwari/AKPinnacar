package com.pinrouter.send

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var fromName: EditText
    private var languageReady = false
    private var pendingPairing: PairingData? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)
        fromName = findViewById(R.id.fromName)
        fromName.setText(prefs.fromName)
        fromName.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) prefs.fromName = fromName.text?.toString().orEmpty()
        }
        findViewById<Button>(R.id.unpair).setOnClickListener {
            prefs.clearPairing()
            refreshStatus()
            Toast.makeText(this, R.string.unpaired, Toast.LENGTH_SHORT).show()
        }
        setupLanguageSpinner()
        handlePairIntent(intent)
        Thread {
            Publisher.flushQueue(prefs)
        }.start()
        refreshStatus()
    }

    private fun setupLanguageSpinner() {
        val spinner = findViewById<Spinner>(R.id.language)
        val tags = listOf(LocaleHelper.SYSTEM, LocaleHelper.EN, LocaleHelper.AR)
        val labels = listOf(
            getString(R.string.language_system),
            getString(R.string.language_english),
            getString(R.string.language_arabic)
        )
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spinner.setSelection(tags.indexOf(prefs.appLanguage).coerceAtLeast(0), false)
        languageReady = true
        spinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long
            ) {
                if (!languageReady) return
                val tag = tags[position]
                if (tag == prefs.appLanguage) return
                prefs.appLanguage = tag
                recreate()
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairIntent(intent)
        refreshStatus()
    }

    override fun onPause() {
        prefs.fromName = fromName.text?.toString().orEmpty()
        super.onPause()
    }

    private fun handlePairIntent(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        val parsed = Prefs.parsePairingUri(uri) ?: run {
            Toast.makeText(this, R.string.invalid_pairing, Toast.LENGTH_LONG).show()
            return
        }
        pendingPairing = parsed
        promptForPin(parsed)
    }

    private fun promptForPin(data: PairingData) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = getString(R.string.pairing_pin_hint)
            maxLines = 1
        }
        val pad = (24 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.pairing_pin_title)
            .setMessage(R.string.pairing_pin_message)
            .setView(container)
            .setPositiveButton(R.string.pairing_pin_confirm) { _, _ ->
                val pin = input.text?.toString().orEmpty()
                if (Prefs.verifyPin(pin, data)) {
                    prefs.savePairing(data)
                    pendingPairing = null
                    Toast.makeText(this, R.string.paired_ok, Toast.LENGTH_LONG).show()
                    refreshStatus()
                } else {
                    Toast.makeText(this, R.string.pairing_pin_wrong, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshStatus() {
        status.text = if (prefs.isPaired) {
            getString(
                R.string.paired_status_mode,
                prefs.topic,
                prefs.relayServer,
                prefs.deliveryMode.wire,
                prefs.localUrl.ifBlank { "—" }
            )
        } else {
            getString(R.string.not_paired)
        }
    }
}
