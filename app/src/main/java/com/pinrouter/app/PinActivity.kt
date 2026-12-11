package com.pinrouter.app

import android.Manifest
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

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    private val pinReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != RelayService.ACTION_PIN) return
            applyIncoming(
                text = intent.getStringExtra(RelayService.EXTRA_TEXT).orEmpty(),
                label = intent.getStringExtra(RelayService.EXTRA_LABEL).orEmpty(),
                from = intent.getStringExtra(RelayService.EXTRA_FROM).orEmpty()
            )
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* proceed either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        status = getString(R.string.waiting_for_pin)
        ensureNotificationPermission()
        RelayService.start(this)
        refreshTargets()
        handleIntent(intent)

        setContent {
            val layoutDir =
                if (LocaleHelper.isRtl(this)) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
                MaterialTheme {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        PinScreen(
                            pin = pinState,
                            targets = targets,
                            status = status,
                            onOpen = { id -> openTarget(id) },
                            onDismiss = { dismissPin() },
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
        val filter = IntentFilter(RelayService.ACTION_PIN)
        ContextCompat.registerReceiver(
            this,
            pinReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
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
                if (text.isNotBlank()) applyIncoming(text, "", getString(R.string.from_share))
            }
            Intent.ACTION_VIEW -> {
                val data = intent.dataString.orEmpty()
                if (data.isNotBlank()) applyIncoming(data, "", getString(R.string.from_link))
            }
            else -> {
                val text = intent.getStringExtra(RelayService.EXTRA_TEXT)
                if (!text.isNullOrBlank()) {
                    applyIncoming(
                        text = text,
                        label = intent.getStringExtra(RelayService.EXTRA_LABEL).orEmpty(),
                        from = intent.getStringExtra(RelayService.EXTRA_FROM).orEmpty()
                    )
                }
            }
        }
    }

    private fun applyIncoming(text: String, label: String, from: String) {
        status = getString(R.string.resolving)
        parseJob?.cancel()
        parseJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val parsed = withContext(Dispatchers.IO) {
                if (LinkExpander.needsExpansion(text) || text.contains("http", ignoreCase = true)) {
                    LinkExpander.expandAndParse(text, label.ifBlank { null })
                } else {
                    Parser.parse(text, label.ifBlank { null })
                }
            }
            pinState = UiPin(parsed = parsed, from = from, raw = text)
            status = if (parsed.hasCoordinates) {
                getString(R.string.ready)
            } else {
                getString(R.string.place_search, parsed.label)
            }
        }
    }

    private fun openTarget(targetId: String) {
        val pin = pinState ?: return
        if (!pin.parsed.hasCoordinates) {
            // place-name fallback — only geo search, never payload URI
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
        status = getString(R.string.waiting_for_pin)
    }

    private fun refreshTargets() {
        targets = Targets.installedTargets(this, prefs)
    }

    companion object {
        @Volatile
        var isInForeground: Boolean = false
    }
}

data class UiPin(
    val parsed: ParsedPin,
    val from: String,
    val raw: String
)

@Composable
private fun PinScreen(
    pin: UiPin?,
    targets: List<NavTarget>,
    status: String,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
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
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onSettings) { Text(stringResource(R.string.settings)) }
        }
        Spacer(Modifier.height(24.dp))
        if (pin == null) {
            Text(
                text = status,
                fontSize = 22.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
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
            Spacer(Modifier.height(32.dp))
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
