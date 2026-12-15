package com.pinnacar.app

import android.Manifest
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PinActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var pinState by mutableStateOf<UiPin?>(null)
    private var targets by mutableStateOf<List<NavTarget>>(emptyList())
    private var status by mutableStateOf("")
    private var parseJob: Job? = null
    /** Avoid Settings ↔ Pin reopen loop after user presses Back. */
    private var launchedSetupSettings = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private val pinReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                RelayService.ACTION_PIN -> applyIncoming(
                    text = intent.getStringExtra(RelayService.EXTRA_TEXT).orEmpty(),
                    label = intent.getStringExtra(RelayService.EXTRA_LABEL).orEmpty(),
                    from = intent.getStringExtra(RelayService.EXTRA_FROM).orEmpty(),
                    deviceId = intent.getStringExtra(RelayService.EXTRA_DEVICE_ID).orEmpty(),
                    deviceStatus = DeviceStatus.fromWire(
                        intent.getStringExtra(RelayService.EXTRA_DEVICE_STATUS)
                    )
                )
                RelayService.ACTION_ALLOWLIST_CHANGED -> {
                    reconcilePinWithAllowlist()
                    refreshIdleStatus()
                }
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* proceed either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        refreshIdleStatus()
        ensureNotificationPermission()
        RelayService.start(this)
        refreshTargets()
        handleIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            openSetupSettings()
        } else {
            maybeOpenSetupSettings()
        }

        setContent {
            val layoutDir =
                if (LocaleHelper.isRtl(this)) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
                PinnacarTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        PinScreen(
                            pin = pinState,
                            targets = targets,
                            status = status,
                            needsSetup = pinState == null && prefs.listDevices().isEmpty(),
                            title = HutIdentity.displayName(this),
                            onOpen = { id -> openTarget(id) },
                            onDismiss = { dismissPin() },
                            onApprove = { approveDevice() },
                            onReject = { confirmRejectDevice() },
                            onBlock = { confirmBlockDevice() },
                            onSettings = {
                                startActivity(Intent(this, SettingsActivity::class.java))
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        isInForeground = true
        val filter = IntentFilter().apply {
            addAction(RelayService.ACTION_PIN)
            addAction(RelayService.ACTION_ALLOWLIST_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            pinReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // Settings may Revoke/Block/Approve/Reset while this activity is paused.
        reconcilePinWithAllowlist()
        refreshIdleStatus()
        refreshTargets()
    }

    override fun onStop() {
        isInForeground = false
        try {
            unregisterReceiver(pinReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                if (text.isNotBlank()) {
                    applyIncoming(text, "", getString(R.string.from_share), "", DeviceStatus.ALLOWED)
                }
            }
            Intent.ACTION_VIEW -> {
                val data = intent.dataString.orEmpty()
                if (data.isNotBlank()) {
                    applyIncoming(data, "", getString(R.string.from_link), "", DeviceStatus.ALLOWED)
                }
            }
            else -> {
                val text = intent.getStringExtra(RelayService.EXTRA_TEXT)
                if (!text.isNullOrBlank()) {
                    applyIncoming(
                        text = text,
                        label = intent.getStringExtra(RelayService.EXTRA_LABEL).orEmpty(),
                        from = intent.getStringExtra(RelayService.EXTRA_FROM).orEmpty(),
                        deviceId = intent.getStringExtra(RelayService.EXTRA_DEVICE_ID).orEmpty(),
                        deviceStatus = DeviceStatus.fromWire(
                            intent.getStringExtra(RelayService.EXTRA_DEVICE_STATUS)
                        )
                    )
                }
            }
        }
    }

    private fun applyIncoming(
        text: String,
        label: String,
        from: String,
        deviceId: String,
        deviceStatus: DeviceStatus
    ) {
        status = getString(R.string.resolving)
        parseJob?.cancel()
        parseJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val parsed = try {
                withContext(Dispatchers.IO) {
                    if (LinkExpander.needsExpansion(text) || text.contains("http", ignoreCase = true)) {
                        LinkExpander.expandAndParse(text, label.ifBlank { null })
                    } else {
                        Parser.parse(text, label.ifBlank { null })
                    }
                }
            } catch (t: Throwable) {
                PinLog.w("parse failed: ${t.javaClass.simpleName}")
                Parser.parse(label.ifBlank { "Shared pin" }, label.ifBlank { null })
            }
            pinState = UiPin(
                parsed = parsed,
                from = from,
                raw = text,
                deviceId = deviceId,
                deviceStatus = deviceStatus
            )
            status = if (deviceStatus == DeviceStatus.PENDING) {
                getString(R.string.device_pending_status)
            } else if (parsed.hasCoordinates) {
                getString(R.string.ready)
            } else {
                getString(R.string.place_search, parsed.label)
            }
        }
    }

    private fun approveDevice() {
        val pin = pinState ?: return
        if (pin.deviceId.isBlank()) {
            PinLog.w("approve ignored: blank deviceId")
            return
        }
        if (prefs.isRevoked(pin.deviceId)) {
            PinLog.w("approve ignored: revoked device=${PinLog.idPrefix(pin.deviceId)}")
            dismissPin()
            return
        }
        val label = pin.from.ifBlank { pin.deviceId }
        prefs.upsertDevice(pin.deviceId, label, DeviceStatus.ALLOWED)
        PinLog.i("approve device=${PinLog.idPrefix(pin.deviceId)}")
        RelayService.cancelPendingDeviceNotification(this, pin.deviceId)
        RelayService.publishPairOkAfterApprove(this, pin.deviceId, label)
        // Pairing handshake has no map destination — close after Approve.
        if (pin.raw.trim() == com.pinnacar.crypto.Crypto.PAIR_REQUEST_TEXT) {
            dismissPin()
            return
        }
        pinState = pin.copy(deviceStatus = DeviceStatus.ALLOWED)
        status = if (pin.parsed.hasCoordinates) {
            getString(R.string.ready)
        } else {
            getString(R.string.place_search, pin.parsed.label)
        }
    }

    private fun confirmRejectDevice() {
        val pin = pinState ?: return
        val id = pin.deviceId.ifBlank { pin.from }
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_reject_title)
            .setMessage(getString(R.string.confirm_reject_body, id))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.device_reject) { _, _ -> rejectDevice() }
            .show()
    }

    private fun confirmBlockDevice() {
        val pin = pinState ?: return
        val id = pin.deviceId.ifBlank { pin.from }
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_block_title)
            .setMessage(getString(R.string.confirm_block_body, id))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.device_block) { _, _ -> blockDevice() }
            .show()
    }

    /** Dismiss this request only — notify phone; they can ask again (not blocked). */
    private fun rejectDevice() {
        val pin = pinState ?: return
        if (pin.deviceId.isNotBlank()) {
            val label = pin.from.ifBlank { pin.deviceId }
            prefs.forgetDevice(pin.deviceId)
            RelayService.cancelPendingDeviceNotification(this, pin.deviceId)
            RelayService.publishRejectedAfterReject(this, pin.deviceId, label)
            PinLog.i("reject (this time) device=${PinLog.idPrefix(pin.deviceId)}")
        }
        dismissPin()
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    /** Remember device as blocked — notify phone; future pins/pair requests are refused. */
    private fun blockDevice() {
        val pin = pinState ?: return
        if (pin.deviceId.isNotBlank()) {
            val label = pin.from.ifBlank { pin.deviceId }
            prefs.upsertDevice(pin.deviceId, label, DeviceStatus.BLOCKED)
            RelayService.cancelPendingDeviceNotification(this, pin.deviceId)
            RelayService.publishBlockedAfterBlock(this, pin.deviceId, label)
            PinLog.i("block device=${PinLog.idPrefix(pin.deviceId)}")
        }
        dismissPin()
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun openTarget(targetId: String) {
        val pin = pinState ?: return
        if (pin.deviceStatus == DeviceStatus.PENDING) return
        if (!pin.parsed.hasCoordinates) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Targets.placeSearchUri(pin.parsed.label))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {
            }
            return
        }
        Targets.launch(this, targetId, pin.parsed, prefs)
    }

    private fun dismissPin() {
        pinState = null
        refreshIdleStatus()
    }

    /** First-run / after reset / after last device revoked: idle copy + open Settings once. */
    private fun refreshIdleStatus() {
        if (pinState != null) return
        status = if (prefs.listDevices().isEmpty()) {
            getString(R.string.setup_pair_hint)
        } else {
            getString(R.string.waiting_paired_hint)
        }
        maybeOpenSetupSettings()
    }

    private fun maybeOpenSetupSettings() {
        if (launchedSetupSettings) return
        if (pinState != null) return
        if (prefs.listDevices().isNotEmpty()) return
        openSetupSettings()
    }

    private fun openSetupSettings() {
        if (launchedSetupSettings) return
        launchedSetupSettings = true
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    /**
     * Align the visible pin card with the allowlist after Settings changes.
     * Revoke/reset → drop card; Block → drop; Approve in Settings → unlock targets.
     */
    private fun reconcilePinWithAllowlist() {
        val pin = pinState ?: return
        if (pin.deviceId.isBlank()) return
        val st = prefs.deviceStatus(pin.deviceId)
        PinLog.d(
            "reconcile device=${PinLog.idPrefix(pin.deviceId)} " +
                "card=${pin.deviceStatus.wire} prefs=${st?.wire ?: "missing"}"
        )
        when (st) {
            null, DeviceStatus.BLOCKED -> dismissPin()
            DeviceStatus.PENDING -> {
                if (pin.deviceStatus != DeviceStatus.PENDING) {
                    pinState = pin.copy(deviceStatus = DeviceStatus.PENDING)
                    status = getString(R.string.device_pending_status)
                }
            }
            DeviceStatus.ALLOWED -> {
                if (pin.deviceStatus != DeviceStatus.ALLOWED) {
                    pinState = pin.copy(deviceStatus = DeviceStatus.ALLOWED)
                    status = if (pin.parsed.hasCoordinates) {
                        getString(R.string.ready)
                    } else {
                        getString(R.string.place_search, pin.parsed.label)
                    }
                }
            }
        }
    }

    private fun refreshTargets() {
        targets = Targets.installedTargets(this, prefs)
    }

    companion object {
        const val EXTRA_OPEN_SETTINGS = "open_settings"
        @Volatile
        var isInForeground: Boolean = false
    }
}

data class UiPin(
    val parsed: ParsedPin,
    val from: String,
    val raw: String,
    val deviceId: String = "",
    val deviceStatus: DeviceStatus = DeviceStatus.ALLOWED
)

@Composable
private fun PinScreen(
    pin: UiPin?,
    targets: List<NavTarget>,
    status: String,
    needsSetup: Boolean,
    title: String,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onBlock: () -> Unit,
    onSettings: () -> Unit
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onSettings) { Text(stringResource(R.string.settings)) }
        }
        Spacer(Modifier.height(24.dp))
        if (pin == null) {
            // Material empty-state: explain purpose + one primary action when setup is needed.
            Text(
                text = status,
                fontSize = if (needsSetup) 18.sp else 22.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            if (needsSetup) {
                Spacer(Modifier.height(24.dp))
                Button(onClick = onSettings, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.setup_open_settings), fontSize = 18.sp)
                }
            }
        } else {
            val fromPart = if (pin.from.isNotBlank()) {
                context.getString(R.string.pin_from, pin.from)
            } else {
                ""
            }
            Text(
                text = "📍 ${pin.parsed.label}$fromPart",
                fontSize = 28.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            if (pin.parsed.hasCoordinates) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "${Parser.formatCoordString(pin.parsed.lat)}, ${Parser.formatCoordString(pin.parsed.lon)}",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(24.dp))
            if (pin.deviceStatus == DeviceStatus.PENDING) {
                Text(
                    text = stringResource(R.string.device_pending_prompt, pin.from.ifBlank { pin.deviceId }),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onApprove, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.device_approve), fontSize = 20.sp)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onReject, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.device_reject), fontSize = 18.sp)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onBlock, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.device_block), fontSize = 18.sp)
                }
            } else {
                targets.forEach { target ->
                    Button(
                        onClick = { onOpen(target.id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                    ) {
                        Text(target.label, fontSize = 20.sp)
                    }
                }
                if (targets.isEmpty()) {
                    Text(stringResource(R.string.no_map_apps), textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.dismiss), fontSize = 18.sp)
                }
            }
        }
    }
}
