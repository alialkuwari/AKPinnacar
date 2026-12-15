package com.pinnacar.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class SettingsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        setContent {
            val layoutDir =
                if (LocaleHelper.isRtl(this)) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
                PinnacarTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        SettingsScreen(
                            prefs = prefs,
                            onBack = { finish() },
                            onResetPairedDevices = {
                                prefs.listDevices().forEach { device ->
                                    RelayService.cancelPendingDeviceNotification(
                                        this@SettingsActivity, device.id
                                    )
                                }
                                prefs.resetChannel()
                                // Must abort ntfy long-poll; start() alone keeps the old topic.
                                RelayService.reloadChannel(this@SettingsActivity)
                                sendBroadcast(
                                    Intent(RelayService.ACTION_ALLOWLIST_CHANGED)
                                        .setPackage(packageName)
                                )
                                // Stay here — empty allowlist; show pairing QR at top.
                            },
                            onResetApp = { performFullAppReset() },
                            onModeChanged = {
                                RelayService.refreshLocal(this@SettingsActivity)
                            },
                            onLanguageChanged = {
                                recreate()
                            }
                        )
                    }
                }
            }
        }
    }

    /** Wipe prefs and open Settings again (empty car → pairing QR first). */
    private fun performFullAppReset() {
        val prefs = Prefs(this)
        prefs.listDevices().forEach { device ->
            RelayService.cancelPendingDeviceNotification(this, device.id)
        }
        prefs.resetApp()
        RelayService.reloadChannel(this)
        // CLEAR_TASK drops this Settings; land on Pin then Settings for pairing.
        startActivity(
            Intent(this, PinActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                putExtra(PinActivity.EXTRA_OPEN_SETTINGS, true)
            }
        )
    }
}

@Composable
private fun SettingsScreen(
    prefs: Prefs,
    onBack: () -> Unit,
    onResetPairedDevices: () -> Unit,
    onResetApp: () -> Unit,
    onModeChanged: () -> Unit,
    onLanguageChanged: () -> Unit
) {
    var relayServer by remember { mutableStateOf(prefs.relayServer) }
    var mapsPreview by remember { mutableStateOf(prefs.mapsPreviewMode) }
    var radarbotPkg by remember { mutableStateOf(prefs.radarbotPackage) }
    var language by remember { mutableStateOf(prefs.appLanguage) }
    var deliveryMode by remember { mutableStateOf(prefs.deliveryMode) }
    var showQr by remember { mutableStateOf(false) }
    var showWebQr by remember { mutableStateOf(false) }
    var resetPairedConfirm by remember { mutableStateOf(false) }
    var resetBlockedConfirm by remember { mutableStateOf(false) }
    var resetAppStep by remember { mutableStateOf(0) } // 0=none, 1=first, 2=second
    var channelVersion by remember { mutableStateOf(0) }
    var devicesTick by remember { mutableStateOf(0) }
    var showBlockedPage by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<DeviceConfirmAction?>(null) }
    val devices = remember(devicesTick, channelVersion) { prefs.listDevices() }
    val lanUrl = remember(deliveryMode, channelVersion) { prefs.lanBaseUrl().orEmpty() }
    val webPairUrl = remember(deliveryMode, channelVersion, lanUrl) { prefs.webPairingUrl() }
    val leafPin = remember(channelVersion, lanUrl) { prefs.leafCertPin }
    val scope = rememberCoroutineScope()
    var modeRefreshJob by remember { mutableStateOf<Job?>(null) }
    val appContext = LocalContext.current.applicationContext
    val awaitingDevices = devices.filter { it.status == DeviceStatus.PENDING }
    val pairedOnly = devices.filter { it.status == DeviceStatus.ALLOWED }
    val blockedDevices = devices.filter { it.status == DeviceStatus.BLOCKED }

    fun selectLanguage(tag: String) {
        if (language == tag) return
        language = tag
        prefs.appLanguage = tag
        onLanguageChanged()
    }

    fun setMode(mode: DeliveryMode) {
        if (deliveryMode == mode) return
        // Update UI + prefs immediately; debounce the heavy LAN TLS refresh.
        deliveryMode = mode
        prefs.deliveryMode = mode
        modeRefreshJob?.cancel()
        modeRefreshJob = scope.launch {
            delay(300)
            onModeChanged()
        }
    }

    fun applyDeviceAction(action: DeviceConfirmAction) {
        when (action.kind) {
            DeviceConfirmKind.REJECT -> {
                prefs.forgetDevice(action.deviceId)
                RelayService.cancelPendingDeviceNotification(appContext, action.deviceId)
                RelayService.publishRejectedAfterReject(
                    appContext, action.deviceId, action.label
                )
            }
            DeviceConfirmKind.BLOCK -> {
                prefs.upsertDevice(action.deviceId, action.label, DeviceStatus.BLOCKED)
                RelayService.cancelPendingDeviceNotification(appContext, action.deviceId)
                RelayService.publishBlockedAfterBlock(
                    appContext, action.deviceId, action.label
                )
            }
            DeviceConfirmKind.REVOKE -> {
                prefs.revokeDevice(action.deviceId)
                RelayService.cancelPendingDeviceNotification(appContext, action.deviceId)
                appContext.sendBroadcast(
                    Intent(RelayService.ACTION_ALLOWLIST_CHANGED)
                        .setPackage(appContext.packageName)
                )
            }
            DeviceConfirmKind.UNBLOCK -> {
                prefs.forgetDevice(action.deviceId)
                appContext.sendBroadcast(
                    Intent(RelayService.ACTION_ALLOWLIST_CHANGED)
                        .setPackage(appContext.packageName)
                )
            }
        }
        devicesTick++
        pendingAction = null
    }

    if (showBlockedPage) {
        BlockedDevicesPage(
            blockedDevices = blockedDevices,
            onBack = { showBlockedPage = false },
            onUnblock = { device ->
                pendingAction = DeviceConfirmAction(
                    DeviceConfirmKind.UNBLOCK,
                    device.id,
                    device.label.ifBlank { device.id }
                )
            },
            onResetAll = { resetBlockedConfirm = true }
        )
        pendingAction?.let { action ->
            DeviceConfirmDialog(
                action = action,
                onDismiss = { pendingAction = null },
                onConfirm = { applyDeviceAction(action) }
            )
        }
        if (resetBlockedConfirm) {
            AlertDialog(
                onDismissRequest = { resetBlockedConfirm = false },
                title = { Text(stringResource(R.string.reset_blocked_devices_title)) },
                text = { Text(stringResource(R.string.reset_blocked_devices_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        prefs.clearBlockedDevices()
                        devicesTick++
                        appContext.sendBroadcast(
                            Intent(RelayService.ACTION_ALLOWLIST_CHANGED)
                                .setPackage(appContext.packageName)
                        )
                        resetBlockedConfirm = false
                    }) { Text(stringResource(R.string.reset)) }
                },
                dismissButton = {
                    TextButton(onClick = { resetBlockedConfirm = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(20.dp)
            .verticalScroll(rememberScrollState())
    ) {
        // Leading edge (left in LTR / LH cabin): HUs often have no system Back.
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) {
                Text("←  ${stringResource(R.string.back)}")
            }
            Text(
                stringResource(R.string.settings),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
        Spacer(Modifier.height(16.dp))

        // 1. Pairing first — primary HU job
        Text(stringResource(R.string.car_channel), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.topic_label, prefs.topic), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { showQr = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.show_pairing_qr))
        }
        Spacer(Modifier.height(8.dp))
        if (webPairUrl != null) {
            Button(onClick = { showWebQr = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.show_web_pairing_qr))
            }
        } else {
            Text(
                stringResource(R.string.web_pair_need_lan),
                style = MaterialTheme.typography.bodySmall
            )
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        // 2. Who can send — awaiting vs paired (blocked is a separate page)
        Text(stringResource(R.string.paired_devices_hint), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.awaiting_approval), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        if (awaitingDevices.isEmpty()) {
            Text(stringResource(R.string.no_awaiting_devices), style = MaterialTheme.typography.bodySmall)
        } else {
            awaitingDevices.forEach { device ->
                val name = device.label.ifBlank { device.id }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(name)
                        Text(device.id, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = {
                        prefs.upsertDevice(device.id, device.label, DeviceStatus.ALLOWED)
                        RelayService.cancelPendingDeviceNotification(appContext, device.id)
                        RelayService.publishPairOkAfterApprove(
                            appContext, device.id, device.label
                        )
                        devicesTick++
                    }) { Text(stringResource(R.string.device_approve)) }
                    TextButton(onClick = {
                        pendingAction = DeviceConfirmAction(
                            DeviceConfirmKind.REJECT, device.id, name
                        )
                    }) { Text(stringResource(R.string.device_reject)) }
                    TextButton(onClick = {
                        pendingAction = DeviceConfirmAction(
                            DeviceConfirmKind.BLOCK, device.id, name
                        )
                    }) { Text(stringResource(R.string.device_block)) }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.paired_devices), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        if (pairedOnly.isEmpty()) {
            Text(stringResource(R.string.no_devices), style = MaterialTheme.typography.bodySmall)
        } else {
            pairedOnly.forEach { device ->
                val name = device.label.ifBlank { device.id }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(name)
                        Text(device.id, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = {
                        pendingAction = DeviceConfirmAction(
                            DeviceConfirmKind.REVOKE, device.id, name
                        )
                    }) { Text(stringResource(R.string.device_revoke)) }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedButton(
            onClick = { showBlockedPage = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.blocked_devices_open, blockedDevices.size))
        }

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { resetPairedConfirm = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.reset_paired_devices))
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        // 3. How pins arrive
        Text(stringResource(R.string.delivery_mode), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.delivery_mode_hint), style = MaterialTheme.typography.bodySmall)
        LanguageRow(
            selected = deliveryMode == DeliveryMode.ONLINE,
            label = stringResource(R.string.mode_online),
            onClick = { setMode(DeliveryMode.ONLINE) }
        )
        LanguageRow(
            selected = deliveryMode == DeliveryMode.LOCAL,
            label = stringResource(R.string.mode_local),
            onClick = { setMode(DeliveryMode.LOCAL) }
        )
        LanguageRow(
            selected = deliveryMode == DeliveryMode.AUTO,
            label = stringResource(R.string.mode_auto),
            onClick = { setMode(DeliveryMode.AUTO) }
        )
        Text(
            stringResource(R.string.local_url_status, lanUrl.ifBlank { "—" }),
            style = MaterialTheme.typography.bodySmall
        )
        if (leafPin.isNotBlank()) {
            Text(
                stringResource(R.string.cert_fingerprint, leafPin.take(16) + "…"),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                stringResource(R.string.cert_ca_hint),
                style = MaterialTheme.typography.bodySmall
            )
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        // 4. What opens on a pin
        Text(stringResource(R.string.google_maps_section), style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = !mapsPreview, onClick = {
                mapsPreview = false
                prefs.mapsPreviewMode = false
            })
            Text(stringResource(R.string.maps_navigate))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = mapsPreview, onClick = {
                mapsPreview = true
                prefs.mapsPreviewMode = true
            })
            Text(stringResource(R.string.maps_preview))
        }

        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.pin_apps), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.pin_apps_hint), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Targets.RADARBOT_PACKAGE_CANDIDATES.forEach { pkg ->
            LanguageRow(
                selected = radarbotPkg == pkg,
                label = pkg,
                onClick = {
                    radarbotPkg = pkg
                    prefs.radarbotPackage = pkg
                }
            )
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        // 5. Language (infrequent)
        Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.language_hint), style = MaterialTheme.typography.bodySmall)
        LanguageRow(
            selected = language == LocaleHelper.SYSTEM,
            label = stringResource(R.string.language_system),
            onClick = { selectLanguage(LocaleHelper.SYSTEM) }
        )
        LanguageRow(
            selected = language == LocaleHelper.EN,
            label = stringResource(R.string.language_english),
            onClick = { selectLanguage(LocaleHelper.EN) }
        )
        LanguageRow(
            selected = language == LocaleHelper.AR,
            label = stringResource(R.string.language_arabic),
            onClick = { selectLanguage(LocaleHelper.AR) }
        )

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        // 6. Advanced + factory wipe last
        OutlinedTextField(
            value = relayServer,
            onValueChange = {
                relayServer = it
                prefs.relayServer = it
            },
            label = { Text(stringResource(R.string.relay_server_url)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { resetAppStep = 1 },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.reset_app))
        }

        if (showQr) {
            val url = prefs.pairingUrl()
            AlertDialog(
                onDismissRequest = { showQr = false },
                confirmButton = {
                    TextButton(onClick = { showQr = false }) { Text(stringResource(R.string.close)) }
                },
                title = { Text(stringResource(R.string.pair_android_phone)) },
                text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            stringResource(R.string.pair_qr_hint),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(8.dp))
                        val bitmap = remember(url, channelVersion) { qrBitmap(url) }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = stringResource(R.string.show_pairing_qr),
                                modifier = Modifier.size(260.dp)
                            )
                        }
                    }
                }
            )
        }

        if (showWebQr) {
            val url = webPairUrl
            if (url == null) {
                showWebQr = false
            } else {
            AlertDialog(
                onDismissRequest = { showWebQr = false },
                confirmButton = {
                    TextButton(onClick = { showWebQr = false }) { Text(stringResource(R.string.close)) }
                },
                title = { Text(stringResource(R.string.pair_web_title)) },
                text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            stringResource(R.string.pair_web_hint),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(8.dp))
                        val bitmap = remember(url, channelVersion) { qrBitmap(url) }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = stringResource(R.string.show_web_pairing_qr),
                                modifier = Modifier.size(260.dp)
                            )
                        }
                    }
                }
            )
            }
        }

        pendingAction?.let { action ->
            DeviceConfirmDialog(
                action = action,
                onDismiss = { pendingAction = null },
                onConfirm = { applyDeviceAction(action) }
            )
        }

        if (resetPairedConfirm) {
            AlertDialog(
                onDismissRequest = { resetPairedConfirm = false },
                title = { Text(stringResource(R.string.reset_paired_devices_title)) },
                text = { Text(stringResource(R.string.reset_paired_devices_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        onResetPairedDevices()
                        channelVersion++
                        devicesTick++
                        resetPairedConfirm = false
                    }) { Text(stringResource(R.string.reset)) }
                },
                dismissButton = {
                    TextButton(onClick = { resetPairedConfirm = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }

        if (resetAppStep == 1) {
            AlertDialog(
                onDismissRequest = { resetAppStep = 0 },
                title = { Text(stringResource(R.string.reset_app_title)) },
                text = { Text(stringResource(R.string.reset_app_body)) },
                confirmButton = {
                    TextButton(onClick = { resetAppStep = 2 }) {
                        Text(stringResource(R.string.continue_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { resetAppStep = 0 }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }

        if (resetAppStep == 2) {
            AlertDialog(
                onDismissRequest = { resetAppStep = 0 },
                title = { Text(stringResource(R.string.reset_app_confirm_title)) },
                text = { Text(stringResource(R.string.reset_app_confirm_body)) },
                confirmButton = {
                    TextButton(onClick = onResetApp) {
                        Text(stringResource(R.string.reset))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { resetAppStep = 0 }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
    }
}

private enum class DeviceConfirmKind { REJECT, BLOCK, REVOKE, UNBLOCK }

private data class DeviceConfirmAction(
    val kind: DeviceConfirmKind,
    val deviceId: String,
    val label: String
)

@Composable
private fun DeviceConfirmDialog(
    action: DeviceConfirmAction,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val title = when (action.kind) {
        DeviceConfirmKind.REJECT -> stringResource(R.string.confirm_reject_title)
        DeviceConfirmKind.BLOCK -> stringResource(R.string.confirm_block_title)
        DeviceConfirmKind.REVOKE -> stringResource(R.string.confirm_revoke_title)
        DeviceConfirmKind.UNBLOCK -> stringResource(R.string.confirm_unblock_title)
    }
    val who = action.deviceId.ifBlank { action.label }
    val body = when (action.kind) {
        DeviceConfirmKind.REJECT -> stringResource(R.string.confirm_reject_body, who)
        DeviceConfirmKind.BLOCK -> stringResource(R.string.confirm_block_body, who)
        DeviceConfirmKind.REVOKE -> stringResource(R.string.confirm_revoke_body, action.label.ifBlank { who })
        DeviceConfirmKind.UNBLOCK -> stringResource(R.string.confirm_unblock_body, who)
    }
    val confirmLabel = when (action.kind) {
        DeviceConfirmKind.REJECT -> stringResource(R.string.device_reject)
        DeviceConfirmKind.BLOCK -> stringResource(R.string.device_block)
        DeviceConfirmKind.REVOKE -> stringResource(R.string.device_revoke)
        DeviceConfirmKind.UNBLOCK -> stringResource(R.string.device_unblock)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

@Composable
private fun BlockedDevicesPage(
    blockedDevices: List<DeviceRecord>,
    onBack: () -> Unit,
    onUnblock: (DeviceRecord) -> Unit,
    onResetAll: () -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(20.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) {
                Text("←  ${stringResource(R.string.back)}")
            }
            Text(
                stringResource(R.string.blocked_devices),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.blocked_devices_hint), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        if (blockedDevices.isEmpty()) {
            Text(stringResource(R.string.no_blocked_devices), style = MaterialTheme.typography.bodySmall)
        } else {
            blockedDevices.forEach { device ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(device.label.ifBlank { device.id })
                        Text(device.id, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { onUnblock(device) }) {
                        Text(stringResource(R.string.device_unblock))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = onResetAll,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.reset_blocked_devices))
            }
        }
    }
}

@Composable
private fun LanguageRow(selected: Boolean, label: String, onClick: () -> Unit) {
    // Whole row is the hit target (mouse-friendly). Radio keeps onClick so it stays
    // enabled — Material3 treats onClick=null as disabled, which broke checked visuals.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

private fun qrBitmap(content: String): android.graphics.Bitmap? {
    return try {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 512, 512, hints)
        val w = matrix.width
        val h = matrix.height
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565)
        for (x in 0 until w) {
            for (y in 0 until h) {
                bmp.setPixel(x, y, if (matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            }
        }
        bmp
    } catch (_: Exception) {
        null
    }
}
