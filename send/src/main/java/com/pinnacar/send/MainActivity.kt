package com.pinnacar.send

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var statusDetail: TextView
    private lateinit var wizard: View
    private lateinit var pairedPanel: View
    private lateinit var pairedNextSteps: TextView
    private lateinit var fromName: EditText
    private lateinit var carsContainer: LinearLayout
    private var languageReady = false
    private val io = Executors.newSingleThreadExecutor()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)
        statusDetail = findViewById(R.id.statusDetail)
        wizard = findViewById(R.id.wizard)
        pairedPanel = findViewById(R.id.pairedPanel)
        pairedNextSteps = findViewById(R.id.pairedNextSteps)
        fromName = findViewById(R.id.fromName)
        carsContainer = findViewById(R.id.carsContainer)
        fromName.setText(prefs.fromName)
        fromName.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) prefs.fromName = fromName.text?.toString().orEmpty()
        }
        findViewById<Button>(R.id.close).setOnClickListener { finish() }
        setupLanguageSpinner()
        handlePairIntent(intent)
        if (prefs.isPaired) {
            io.execute {
                when (val r = Publisher.flushQueue(prefs)) {
                    is PublishResult.Revoked -> runOnUiThread {
                        ShareTarget.sync(this, prefs.isPaired)
                        refreshStatus()
                        Toast.makeText(this, R.string.revoked_repair, Toast.LENGTH_LONG).show()
                    }
                    else -> Unit
                }
            }
        }
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // Do not auto-probe here — ShareActivity probes, and stacking posts trips ntfy 429.
        // Manual refresh is available per car (Refresh action).
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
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
        if (prefs.isPaired) {
            prefs.fromName = fromName.text?.toString().orEmpty()
        }
        super.onPause()
    }

    private fun handlePairIntent(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        val parsed = Prefs.parsePairingUri(uri) ?: run {
            Toast.makeText(this, R.string.invalid_pairing, Toast.LENGTH_LONG).show()
            return
        }
        val before = prefs.listPairings().size
        prefs.upsertPairing(parsed)
        prefs.showPairedNextSteps = true
        ShareTarget.sync(this, true)
        val msg = if (prefs.listPairings().size > before) R.string.paired_ok_added else R.string.paired_ok
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        refreshStatus()
    }

    private fun confirmUnpair(car: CarPairing) {
        AlertDialog.Builder(this)
            .setTitle(R.string.unpair_confirm_title)
            .setMessage(getString(R.string.unpair_confirm_body, car.label))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.unpair_confirm_action) { _, _ -> startUnpair(car) }
            .show()
    }

    private fun startUnpair(car: CarPairing) {
        Toast.makeText(this, R.string.unpairing, Toast.LENGTH_SHORT).show()
        prefs.fromName = fromName.text?.toString().orEmpty()
        io.execute {
            Publisher.publishUnpair(prefs, car)
            runOnUiThread {
                prefs.removePairing(car.id)
                ShareTarget.sync(this, prefs.isPaired)
                refreshStatus()
                Toast.makeText(this, R.string.unpaired, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun renameCar(car: CarPairing) {
        val input = EditText(this).apply {
            setText(car.label)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.car_rename)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.renamePairing(car.id, input.text?.toString().orEmpty())
                refreshStatus()
            }
            .show()
    }

    private fun refreshStatus() {
        val cars = prefs.listPairings()
        val paired = cars.isNotEmpty()
        ShareTarget.sync(this, paired)
        wizard.visibility = if (paired) View.GONE else View.VISIBLE
        pairedPanel.visibility = if (paired) View.VISIBLE else View.GONE
        carsContainer.removeAllViews()
        if (paired) {
            status.text = getString(R.string.paired_status, cars.size)
            statusDetail.visibility = View.VISIBLE
            statusDetail.text = getString(R.string.paired_status_detail)
            pairedNextSteps.visibility =
                if (prefs.showPairedNextSteps) View.VISIBLE else View.GONE
            val inflater = LayoutInflater.from(this)
            cars.forEach { car ->
                val row = inflater.inflate(R.layout.item_car_row, carsContainer, false)
                row.findViewById<TextView>(R.id.carLabel).text = car.label
                val st = car.shortStatus()
                row.findViewById<TextView>(R.id.carStatus).text = when (st) {
                    CarLinkStatus.CONNECTED -> getString(R.string.car_status_connected)
                    CarLinkStatus.PAIRED -> getString(R.string.car_status_paired)
                }
                row.setOnClickListener { showCarActions(car) }
                carsContainer.addView(row)
            }
        } else {
            status.text = getString(R.string.wizard_status)
            statusDetail.visibility = View.GONE
        }
    }

    private fun showCarActions(car: CarPairing) {
        val items = arrayOf(
            getString(R.string.car_refresh),
            getString(R.string.car_rename),
            getString(R.string.car_unpair)
        )
        AlertDialog.Builder(this)
            .setTitle(car.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> io.execute {
                        Publisher.probe(prefs, car)
                        runOnUiThread { refreshStatus() }
                    }
                    1 -> renameCar(car)
                    2 -> confirmUnpair(car)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
