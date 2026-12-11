package com.pinrouter.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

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
                MaterialTheme {
                    Surface(Modifier.fillMaxSize()) {
                        SettingsScreen(
                            prefs = prefs,
                            onResetChannel = {
                                prefs.resetChannel()
                                RelayService.start(this)
                            },
                            onLanguageChanged = {
                                recreate()
                            },
                            installedPackages = loadLaunchablePackages()
                        )
                    }
                }
            }
        }
    }

    private fun loadLaunchablePackages(): List<Pair<String, String>> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(launcher, 0)
        return activities
            .mapNotNull { resolve ->
                val pkg = resolve.activityInfo.packageName
                val label = resolve.loadLabel(pm).toString()
                pkg to label
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }
}

@Composable
private fun SettingsScreen(
    prefs: Prefs,
    onResetChannel: () -> Unit,
    onLanguageChanged: () -> Unit,
    installedPackages: List<Pair<String, String>>
) {
    var relayServer by remember { mutableStateOf(prefs.relayServer) }
    var senderUrl by remember { mutableStateOf(prefs.senderPageUrl) }
    var mapsPreview by remember { mutableStateOf(prefs.mapsPreviewMode) }
    var radarbotPkg by remember { mutableStateOf(prefs.radarbotPackage) }
    var language by remember { mutableStateOf(prefs.appLanguage) }
    var showQr by remember { mutableStateOf(false) }
    var showWebQr by remember { mutableStateOf(false) }
    var pkgPickerFor by remember { mutableStateOf<String?>(null) }
    var resetConfirm by remember { mutableStateOf(false) }
    var channelVersion by remember { mutableStateOf(0) }

    fun selectLanguage(tag: String) {
        if (language == tag) return
        language = tag
        prefs.appLanguage = tag
        onLanguageChanged()
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(20.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(16.dp))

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

        Text(stringResource(R.string.car_channel), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.topic_label, prefs.topic), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        Button(onClick = { showQr = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.show_pairing_qr))
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = { showWebQr = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.show_web_pairing_qr))
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { resetConfirm = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.reset_car_channel))
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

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
        OutlinedTextField(
            value = radarbotPkg,
            onValueChange = {
                radarbotPkg = it
                prefs.radarbotPackage = it.trim()
            },
            label = { Text(stringResource(R.string.radarbot_package)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        TextButton(onClick = { pkgPickerFor = "radarbot" }) {
            Text(stringResource(R.string.pick_radarbot))
        }

        Spacer(Modifier.height(16.dp))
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
        OutlinedTextField(
            value = senderUrl,
            onValueChange = {
                senderUrl = it
                prefs.senderPageUrl = it
            },
            label = { Text(stringResource(R.string.ios_web_sender_url)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )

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
                        Spacer(Modifier.height(8.dp))
                        Text(url, style = MaterialTheme.typography.bodySmall)
                    }
                }
            )
        }

        if (showWebQr) {
            val url = prefs.webPairingUrl()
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
                        val bitmap = remember(url, channelVersion, senderUrl) { qrBitmap(url) }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = stringResource(R.string.show_web_pairing_qr),
                                modifier = Modifier.size(260.dp)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(url, style = MaterialTheme.typography.bodySmall)
                    }
                }
            )
        }

        if (resetConfirm) {
            AlertDialog(
                onDismissRequest = { resetConfirm = false },
                title = { Text(stringResource(R.string.reset_car_channel_title)) },
                text = { Text(stringResource(R.string.reset_car_channel_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        onResetChannel()
                        channelVersion++
                        resetConfirm = false
                    }) { Text(stringResource(R.string.reset)) }
                },
                dismissButton = {
                    TextButton(onClick = { resetConfirm = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }

        if (pkgPickerFor != null) {
            AlertDialog(
                onDismissRequest = { pkgPickerFor = null },
                title = { Text(stringResource(R.string.installed_apps)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        installedPackages.take(80).forEach { (pkg, label) ->
                            TextButton(onClick = {
                                if (pkgPickerFor == "radarbot") {
                                    radarbotPkg = pkg
                                    prefs.radarbotPackage = pkg
                                }
                                pkgPickerFor = null
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text("$label\n$pkg", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { pkgPickerFor = null }) {
                        Text(stringResource(R.string.close))
                    }
                }
            )
        }
    }
}

@Composable
private fun LanguageRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = Modifier.fillMaxWidth()
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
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
