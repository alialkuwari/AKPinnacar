package com.pinnacar.send

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * System share target: pick a paired car (Bluetooth-style), then send with ack.
 */
class ShareActivity : ComponentActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cancelBtn: Button
    private var pendingText: String = ""
    private var cars: List<CarPairing> = emptyList()
    private var sending = false
    private val cancelled = AtomicBoolean(false)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (!prefs.isPaired) {
            Toast.makeText(this, R.string.scan_qr_first, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        if (!loadPendingFromIntent(intent)) {
            Toast.makeText(this, R.string.no_link, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContentView(R.layout.activity_share)
        list = findViewById(R.id.carList)
        status = findViewById(R.id.shareStatus)
        progress = findViewById(R.id.shareProgress)
        cancelBtn = findViewById(R.id.shareCancel)
        cancelBtn.setOnClickListener { cancelAndClose() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = cancelAndClose()
            }
        )

        bindAndMaybeProbe()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        cancelled.set(false)
        sending = false
        if (!loadPendingFromIntent(intent)) {
            Toast.makeText(this, R.string.no_link, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        bindAndMaybeProbe()
    }

    private fun loadPendingFromIntent(intent: Intent?): Boolean {
        val raw = intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: intent?.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: ""
        pendingText = Publisher.extractShareText(raw)
        return pendingText.isNotBlank()
    }

    private fun cancelAndClose() {
        cancelled.set(true)
        sending = false
        // Drop the whole share task when we are alone in it (WhatsApp → share target).
        // Otherwise finish only this activity (e.g. Main underneath).
        if (isTaskRoot) {
            finishAndRemoveTask()
        } else {
            finish()
        }
    }

    private fun bindAndMaybeProbe() {
        cars = prefs.listApprovedPairings()
        if (cars.isEmpty()) {
            Toast.makeText(this, R.string.scan_qr_first, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        list.isEnabled = false
        bindList()
        list.setOnItemClickListener { _, _, position, _ ->
            if (cancelled.get() || sending || !list.isEnabled) return@setOnItemClickListener
            val car = cars.getOrNull(position) ?: return@setOnItemClickListener
            sending = true
            progress.visibility = View.VISIBLE
            status.text = getString(R.string.share_sending, car.label)
            list.isEnabled = false
            io.execute {
                if (cancelled.get()) return@execute
                Publisher.flushQueue(prefs)
                if (cancelled.get()) return@execute
                val result = Publisher.encryptAndPublish(prefs, car, pendingText)
                runOnUiThread {
                    if (cancelled.get() || isFinishing) return@runOnUiThread
                    handleResult(car, result)
                }
            }
        }

        // Skip probe when Main just refreshed (Connected already) — avoids ntfy 429 races.
        val needProbe = cars.any { it.shortStatus() != CarLinkStatus.CONNECTED }
        if (!needProbe) {
            progress.visibility = View.GONE
            status.text = ""
            list.isEnabled = true
        } else {
            status.setText(R.string.share_probing)
            progress.visibility = View.VISIBLE
            io.execute {
                if (cancelled.get()) return@execute
                cars.forEach {
                    if (cancelled.get()) return@forEach
                    Publisher.probe(prefs, it)
                }
                // Only approved cars belong in Share — never reintroduce awaiting rows.
                cars = prefs.listApprovedPairings()
                runOnUiThread {
                    if (cancelled.get() || isFinishing) return@runOnUiThread
                    progress.visibility = View.GONE
                    status.text = ""
                    bindList()
                    if (!sending) list.isEnabled = true
                }
            }
        }
    }

    private fun bindList() {
        list.adapter = object : BaseAdapter() {
            override fun getCount(): Int = cars.size
            override fun getItem(position: Int): Any = cars[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(this@ShareActivity)
                    .inflate(R.layout.item_car_row, parent, false)
                val car = cars[position]
                view.findViewById<TextView>(R.id.carLabel).text = car.label
                val st = car.shortStatus()
                view.findViewById<TextView>(R.id.carStatus).text = when (st) {
                    CarLinkStatus.CONNECTED -> getString(R.string.car_status_connected)
                    CarLinkStatus.PAIRED -> getString(R.string.car_status_paired)
                    CarLinkStatus.WAITING_APPROVAL -> getString(R.string.car_status_waiting)
                }
                return view
            }
        }
    }

    private fun handleResult(car: CarPairing, result: PublishResult) {
        progress.visibility = View.GONE
        when (result) {
            is PublishResult.Ok -> {
                prefs.showPairedNextSteps = false
                Toast.makeText(this, R.string.sent_ok, Toast.LENGTH_SHORT).show()
                finish()
            }
            is PublishResult.Revoked -> {
                prefs.removePairing(car.id)
                ShareTarget.sync(this, prefs.isPaired)
                Toast.makeText(this, R.string.revoked_repair, Toast.LENGTH_LONG).show()
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
            is PublishResult.Blocked -> {
                prefs.removePairing(car.id)
                ShareTarget.sync(this, prefs.isPaired)
                Toast.makeText(this, R.string.pair_blocked, Toast.LENGTH_LONG).show()
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
            is PublishResult.Rejected -> {
                prefs.removePairing(car.id)
                ShareTarget.sync(this, prefs.isPaired)
                Toast.makeText(this, R.string.pair_rejected, Toast.LENGTH_LONG).show()
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
            is PublishResult.Unreachable -> {
                if (car.mode == DeliveryMode.LOCAL) {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.pair_local_failed_title)
                        .setMessage(R.string.pair_local_failed_body)
                        .setNegativeButton(R.string.cancel) { _, _ ->
                            sending = false
                            list.isEnabled = true
                            status.text = getString(R.string.send_unreachable)
                        }
                        .setPositiveButton(R.string.pair_switch_online) { _, _ ->
                            prefs.setPairingMode(car.id, DeliveryMode.ONLINE)
                            sending = false
                            list.isEnabled = true
                            status.text = getString(R.string.pair_switch_online)
                            // User picks the car again with Online mode.
                        }
                        .show()
                } else {
                    Toast.makeText(this, R.string.send_unreachable, Toast.LENGTH_LONG).show()
                    sending = false
                    list.isEnabled = true
                    status.text = getString(R.string.send_unreachable)
                }
            }
            is PublishResult.NetworkError -> {
                prefs.enqueue(pendingText, "", car.id)
                Toast.makeText(this, R.string.send_network, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        cancelled.set(true)
        io.shutdownNow()
        super.onDestroy()
    }
}
