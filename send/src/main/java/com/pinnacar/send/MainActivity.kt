package com.pinnacar.send

import android.app.AlertDialog
import android.content.ClipboardManager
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
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var statusDetail: TextView
    private lateinit var wizard: View
    private lateinit var pairedPanel: View
    private lateinit var pairedNextSteps: TextView
    private lateinit var howToPaired: TextView
    private lateinit var awaitingHeader: TextView
    private lateinit var awaitingContainer: LinearLayout
    private lateinit var pairedHeader: TextView
    private lateinit var fromName: EditText
    private lateinit var carsContainer: LinearLayout
    private var languageReady = false
    private val io = Executors.newSingleThreadExecutor()

    private val scanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uriText = result.data?.getStringExtra(ScanActivity.EXTRA_PAIR_URI).orEmpty()
        if (uriText.isBlank()) return@registerForActivityResult
        beginPairing(Uri.parse(uriText))
    }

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
        howToPaired = findViewById(R.id.howToPaired)
        awaitingHeader = findViewById(R.id.awaitingHeader)
        awaitingContainer = findViewById(R.id.awaitingContainer)
        pairedHeader = findViewById(R.id.pairedHeader)
        fromName = findViewById(R.id.fromName)
        carsContainer = findViewById(R.id.carsContainer)
        fromName.setText(prefs.fromName)
        fromName.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) prefs.fromName = fromName.text?.toString().orEmpty()
        }
        findViewById<Button>(R.id.close).setOnClickListener { finish() }
        findViewById<Button>(R.id.scanQr).setOnClickListener {
            scanLauncher.launch(Intent(this, ScanActivity::class.java))
        }
        findViewById<Button>(R.id.scanQrPaired).setOnClickListener {
            scanLauncher.launch(Intent(this, ScanActivity::class.java))
        }
        findViewById<Button>(R.id.addManual).setOnClickListener { promptManualPairing() }
        findViewById<Button>(R.id.addManualPaired).setOnClickListener { promptManualPairing() }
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
                    is PublishResult.Blocked -> runOnUiThread {
                        ShareTarget.sync(this, prefs.isPaired)
                        refreshStatus()
                        Toast.makeText(this, R.string.pair_blocked, Toast.LENGTH_LONG).show()
                    }
                    is PublishResult.Rejected -> runOnUiThread {
                        ShareTarget.sync(this, prefs.isPaired)
                        refreshStatus()
                        Toast.makeText(this, R.string.pair_rejected, Toast.LENGTH_LONG).show()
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
        if (prefs.listPairings().isNotEmpty()) {
            prefs.fromName = fromName.text?.toString().orEmpty()
        }
        super.onPause()
    }

    private fun handlePairIntent(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        beginPairing(uri)
    }

    private fun promptManualPairing() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = EditText(this).apply {
            hint = getString(R.string.add_manual_hint)
            minLines = 3
            maxLines = 6
            setTextIsSelectable(true)
        }
        // Clipboard is read only when the user taps Paste (not on dialog open).
        val paste = Button(this).apply {
            text = getString(R.string.add_manual_paste)
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip
                val pasted = if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0).text?.toString()?.trim().orEmpty()
                } else {
                    ""
                }
                if (pasted.isBlank()) {
                    Toast.makeText(this@MainActivity, R.string.add_manual_clipboard_empty, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    input.setText(pasted)
                    input.setSelection(pasted.length)
                }
            }
        }
        box.addView(input)
        box.addView(paste)
        AlertDialog.Builder(this)
            .setTitle(R.string.add_manual_title)
            .setMessage(R.string.add_manual_hint)
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.add_manual_action) { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (raw.isBlank()) {
                    Toast.makeText(this, R.string.invalid_pairing, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                beginPairing(Uri.parse(raw))
            }
            .show()
    }

    private fun beginPairing(uri: Uri) {
        val parsed = Prefs.parsePairingUri(uri) ?: run {
            Toast.makeText(this, R.string.invalid_pairing, Toast.LENGTH_LONG).show()
            return
        }
        val existing = prefs.listPairings().firstOrNull { it.topic == parsed.topic }
        val name = existing?.label ?: Prefs.defaultLabel(parsed.topic)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.pair_confirm_title, name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.pair_confirm_action) { _, _ ->
                startPairingRequest(parsed)
            }
            .show()
    }

    private fun startPairingRequest(parsed: PairingData) {
        prefs.fromName = fromName.text?.toString().orEmpty()
        val car = prefs.upsertPairing(parsed)
        ShareTarget.sync(this, prefs.isPaired)
        refreshStatus()
        Toast.makeText(this, R.string.pair_waiting_approve, Toast.LENGTH_LONG).show()
        runPairApproval(car)
    }

    private fun runPairApproval(car: CarPairing) {
        io.execute {
            // Soft Play Integrity (fail-open). Does not block sideload / emu.
            DeviceIntegrity.warmCheck(this, "${car.deviceId}|${car.topic}")
            val fresh = prefs.pairing(car.id) ?: car
            val result = Publisher.requestPairApproval(prefs, fresh)
            runOnUiThread { handlePairResult(fresh, result) }
        }
    }

    private fun handlePairResult(car: CarPairing, result: PublishResult) {
        when (result) {
            is PublishResult.Ok -> {
                prefs.markApproved(car.id)
                prefs.showPairedNextSteps = true
                ShareTarget.sync(this, true)
                refreshStatus()
                val msg = if (prefs.listApprovedPairings().size > 1) {
                    R.string.paired_ok_added
                } else {
                    R.string.paired_ok
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            is PublishResult.Revoked -> {
                prefs.removePairing(car.id)
                ShareTarget.sync(this, prefs.isPaired)
                refreshStatus()
                Toast.makeText(this, R.string.revoked_repair, Toast.LENGTH_LONG).show()
            }
            is PublishResult.Blocked -> {
                // Do not leave a stuck "waiting" car — Block is a clear no.
                prefs.removePairing(car.id)
                ShareTarget.sync(this, prefs.isPaired)
                refreshStatus()
                Toast.makeText(this, R.string.pair_blocked, Toast.LENGTH_LONG).show()
            }
            is PublishResult.Rejected -> {
                // Keep the car so Unpair / Retry Approve work (Reject ≠ Block).
                ShareTarget.sync(this, prefs.isPaired)
                refreshStatus()
                Toast.makeText(this, R.string.pair_rejected, Toast.LENGTH_LONG).show()
            }
            is PublishResult.Unreachable, is PublishResult.NetworkError -> {
                refreshStatus()
                if (car.mode == DeliveryMode.LOCAL) {
                    offerSwitchToOnline(car)
                } else {
                    Toast.makeText(this, R.string.pair_approve_timeout, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun offerSwitchToOnline(car: CarPairing) {
        AlertDialog.Builder(this)
            .setTitle(R.string.pair_local_failed_title)
            .setMessage(R.string.pair_local_failed_body)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.pair_switch_online) { _, _ ->
                prefs.setPairingMode(car.id, DeliveryMode.ONLINE)
                val updated = prefs.pairing(car.id) ?: return@setPositiveButton
                Toast.makeText(this, R.string.pair_waiting_approve, Toast.LENGTH_SHORT).show()
                runPairApproval(updated)
            }
            .show()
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
            if (car.approved) {
                Publisher.publishUnpair(prefs, car)
            }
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
        val waiting = cars.filter { !it.approved }
        val paired = cars.filter { it.approved }
        val hasAny = cars.isNotEmpty()
        val approved = paired.isNotEmpty()
        ShareTarget.sync(this, approved)
        // Panel covers both awaiting + paired; wizard only when empty.
        wizard.visibility = if (hasAny) View.GONE else View.VISIBLE
        pairedPanel.visibility = if (hasAny) View.VISIBLE else View.GONE
        awaitingContainer.removeAllViews()
        carsContainer.removeAllViews()
        if (hasAny) {
            status.text = if (approved) {
                getString(R.string.paired_status, paired.size)
            } else {
                getString(R.string.pair_status_waiting)
            }
            statusDetail.visibility = View.VISIBLE
            statusDetail.text = getString(R.string.paired_status_detail)
            pairedNextSteps.visibility =
                if (prefs.showPairedNextSteps && approved) View.VISIBLE else View.GONE
            howToPaired.visibility = if (approved) View.VISIBLE else View.GONE
            awaitingHeader.visibility = if (waiting.isNotEmpty()) View.VISIBLE else View.GONE
            pairedHeader.visibility = if (paired.isNotEmpty()) View.VISIBLE else View.GONE
            val inflater = LayoutInflater.from(this)
            waiting.forEach { car ->
                awaitingContainer.addView(inflateCarRow(inflater, awaitingContainer, car))
            }
            paired.forEach { car ->
                carsContainer.addView(inflateCarRow(inflater, carsContainer, car))
            }
        } else {
            status.text = getString(R.string.wizard_status)
            statusDetail.visibility = View.GONE
            awaitingHeader.visibility = View.GONE
            pairedHeader.visibility = View.GONE
            howToPaired.visibility = View.GONE
            pairedNextSteps.visibility = View.GONE
        }
    }

    private fun inflateCarRow(
        inflater: LayoutInflater,
        parent: LinearLayout,
        car: CarPairing
    ): View {
        val row = inflater.inflate(R.layout.item_car_row, parent, false)
        row.findViewById<TextView>(R.id.carLabel).text = car.label
        val st = car.shortStatus()
        row.findViewById<TextView>(R.id.carStatus).text = when (st) {
            CarLinkStatus.CONNECTED -> getString(R.string.car_status_connected)
            CarLinkStatus.PAIRED -> getString(R.string.car_status_paired)
            CarLinkStatus.WAITING_APPROVAL -> getString(R.string.car_status_waiting)
        }
        row.setOnClickListener { showCarActions(car) }
        return row
    }

    private fun showCarActions(car: CarPairing) {
        val items = if (car.approved) {
            arrayOf(
                getString(R.string.car_refresh),
                getString(R.string.car_rename),
                getString(R.string.car_unpair)
            )
        } else {
            arrayOf(
                getString(R.string.car_retry_approve),
                getString(R.string.car_unpair)
            )
        }
        AlertDialog.Builder(this)
            .setTitle(car.label)
            .setItems(items) { _, which ->
                if (!car.approved) {
                    when (which) {
                        0 -> {
                            Toast.makeText(this, R.string.pair_waiting_approve, Toast.LENGTH_SHORT).show()
                            runPairApproval(car)
                        }
                        1 -> confirmUnpair(car)
                    }
                } else {
                    when (which) {
                        0 -> io.execute {
                            Publisher.probe(prefs, car)
                            runOnUiThread { refreshStatus() }
                        }
                        1 -> renameCar(car)
                        2 -> confirmUnpair(car)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
