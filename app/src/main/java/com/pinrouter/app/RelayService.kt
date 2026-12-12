package com.pinrouter.app

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class RelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: Prefs
    private var listenJob: Job? = null
    private val reconnectNow = AtomicBoolean(false)
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var localServer: LocalPinServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        ensureChannels()
        registerNetworkCallback()
        promoteForeground()
        syncLocalServer()
        startListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_LOCAL -> {
                syncLocalServer()
                return START_STICKY
            }
        }
        promoteForeground()
        syncLocalServer()
        if (listenJob?.isActive != true) startListening()
        return START_STICKY
    }

    private fun promoteForeground() {
        ServiceCompat.startForeground(
            this,
            NOTIF_SERVICE,
            buildServiceNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun abortListenConnection() {
        try {
            activeConnection.getAndSet(null)?.disconnect()
        } catch (_: Exception) {
        }
    }

    private fun syncLocalServer() {
        localServer?.stop()
        localServer = null
        val mode = prefs.deliveryMode
        val needLocal = mode == DeliveryMode.LOCAL || mode == DeliveryMode.AUTO
        if (!needLocal) return
        val bindHost = Prefs.ipv4LanAddress() ?: return
        val server = LocalPinServer(prefs.localPort, bindHost) { body ->
            ingestCiphertext(body)
        }
        localServer = server
        server.start()
    }

    override fun onDestroy() {
        listenJob?.cancel()
        abortListenConnection()
        localServer?.stop()
        localServer = null
        unregisterNetworkCallback()
        scope.cancel()
        super.onDestroy()
    }

    private fun startListening() {
        listenJob?.cancel()
        listenJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive) {
                val mode = prefs.deliveryMode
                if (mode == DeliveryMode.LOCAL) {
                    // Local-only: do not poll ntfy; sleep and re-check mode / reconnect.
                    var waited = 0L
                    while (waited < 5_000L && isActive) {
                        if (reconnectNow.compareAndSet(true, false)) break
                        if (prefs.deliveryMode != DeliveryMode.LOCAL) break
                        delay(200L)
                        waited += 200L
                    }
                    continue
                }
                try {
                    listenOnce()
                    backoffMs = 1_000L
                } catch (_: Exception) {
                    // fall through to backoff
                }
                var waited = 0L
                while (waited < backoffMs && isActive) {
                    if (reconnectNow.compareAndSet(true, false)) break
                    delay(200L)
                    waited += 200L
                }
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun listenOnce() {
        val server = prefs.relayServer.trimEnd('/')
        val topic = prefs.topic
        val since = prefs.lastMessageId
        val path = if (since.isNotBlank()) {
            "$server/$topic/json?since=$since"
        } else {
            "$server/$topic/json"
        }
        val connection = (URL(path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 0
            requestMethod = "GET"
            setRequestProperty("Accept", "application/x-ndjson, application/json")
        }
        activeConnection.set(connection)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    handleNtfyLine(line)
                }
            }
        } finally {
            activeConnection.compareAndSet(connection, null)
            connection.disconnect()
        }
    }

    private fun handleNtfyLine(line: String) {
        val obj = try {
            JSONObject(line)
        } catch (_: Exception) {
            return
        }
        val event = obj.optString("event", "")
        if (event != "message") return
        val id = obj.optString("id", "")
        if (id.isNotBlank()) prefs.lastMessageId = id

        val body = obj.optString("message", obj.optString("body", ""))
        ingestCiphertext(body)
    }

    private fun ingestCiphertext(body: String) {
        if (body.isBlank()) return
        if (body.toByteArray(Charsets.UTF_8).size > Crypto.MAX_CIPHERTEXT_BYTES * 2) return

        val payload = Crypto.decryptAndValidate(
            key = prefs.keyBytes(),
            ciphertextB64 = body,
            alreadySeen = { prefs.hasSeenId(it) }
        ) ?: return

        prefs.markSeenId(payload.id)

        val deviceId = payload.deviceId.ifBlank { PinPayload.DEVICE_WEB }
        val label = payload.from.ifBlank { deviceId }
        when (prefs.deviceStatus(deviceId)) {
            DeviceStatus.BLOCKED -> return
            DeviceStatus.ALLOWED -> deliverPin(payload, DeviceStatus.ALLOWED)
            DeviceStatus.PENDING -> deliverPin(payload, DeviceStatus.PENDING)
            null -> {
                prefs.upsertDevice(deviceId, label, DeviceStatus.PENDING)
                deliverPin(payload, DeviceStatus.PENDING)
            }
        }
    }

    private fun deliverPin(payload: PinPayload, deviceStatus: DeviceStatus) {
        val deviceId = payload.deviceId.ifBlank { PinPayload.DEVICE_WEB }
        val intent = Intent(ACTION_PIN).apply {
            setPackage(packageName)
            putExtra(EXTRA_TEXT, payload.text)
            putExtra(EXTRA_LABEL, payload.label)
            putExtra(EXTRA_FROM, payload.from)
            putExtra(EXTRA_ID, payload.id)
            putExtra(EXTRA_DEVICE_ID, deviceId)
            putExtra(EXTRA_DEVICE_STATUS, deviceStatus.wire)
        }
        sendBroadcast(intent)

        if (PinActivity.isInForeground) return

        showPinNotification(payload, deviceStatus)
        // PENDING: notification only — no fullscreen / bring-to-front (accidental QR spam).
        if (deviceStatus != DeviceStatus.PENDING) {
            bringPinUiToFront(payload, deviceStatus)
        }
    }

    private fun pinOpenIntent(payload: PinPayload, deviceStatus: DeviceStatus): Intent {
        val deviceId = payload.deviceId.ifBlank { PinPayload.DEVICE_WEB }
        return Intent(this, PinActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TEXT, payload.text)
            putExtra(EXTRA_LABEL, payload.label)
            putExtra(EXTRA_FROM, payload.from)
            putExtra(EXTRA_ID, payload.id)
            putExtra(EXTRA_DEVICE_ID, deviceId)
            putExtra(EXTRA_DEVICE_STATUS, deviceStatus.wire)
        }
    }

    private fun bringPinUiToFront(payload: PinPayload, deviceStatus: DeviceStatus) {
        val pi = PendingIntent.getActivity(
            this,
            payload.id.hashCode() xor 0x51,
            pinOpenIntent(payload, deviceStatus),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                )
                pi.send(this, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
        } catch (_: Exception) {
            try {
                startActivity(pinOpenIntent(payload, deviceStatus))
            } catch (_: Exception) {
            }
        }
    }

    private fun showPinNotification(payload: PinPayload, deviceStatus: DeviceStatus) {
        val open = pinOpenIntent(payload, deviceStatus)
        val pi = PendingIntent.getActivity(
            this, payload.id.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (deviceStatus == DeviceStatus.PENDING) {
            getString(R.string.notification_new_device)
        } else {
            payload.label.ifBlank { getString(R.string.notification_new_pin) }
        }
        val text = if (payload.from.isNotBlank()) {
            getString(R.string.notification_from, payload.from)
        } else {
            getString(R.string.notification_tap_to_open)
        }
        val pending = deviceStatus == DeviceStatus.PENDING
        val builder = NotificationCompat.Builder(this, CHANNEL_PINS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(
                if (pending) NotificationCompat.PRIORITY_DEFAULT
                else NotificationCompat.PRIORITY_HIGH
            )
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pi)
        if (pending) {
            builder.setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
        } else {
            builder
                .setDefaults(Notification.DEFAULT_ALL)
                .setFullScreenIntent(pi, true)
        }
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_PIN_BASE + (payload.id.hashCode() and 0xFFFF), builder.build())
    }

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, getString(R.string.channel_service), NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PINS, getString(R.string.channel_pins), NotificationManager.IMPORTANCE_HIGH).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
        )
    }

    private fun buildServiceNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, PinActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_listening))
            .setOngoing(true)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                reconnectNow.set(true)
                abortListenConnection()
            }

            override fun onLost(network: Network) {
                reconnectNow.set(true)
                abortListenConnection()
            }

            override fun onUnavailable() {
                reconnectNow.set(true)
                abortListenConnection()
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    reconnectNow.set(true)
                }
            }
        }
        networkCallback = callback
        cm.registerNetworkCallback(
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(),
            callback
        )
    }

    private fun unregisterNetworkCallback() {
        val callback = networkCallback ?: return
        try {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
        } catch (_: Exception) {
        }
        networkCallback = null
    }

    companion object {
        const val ACTION_PIN = "com.pinrouter.app.ACTION_PIN"
        const val ACTION_STOP = "com.pinrouter.app.ACTION_STOP"
        const val ACTION_REFRESH_LOCAL = "com.pinrouter.app.ACTION_REFRESH_LOCAL"
        const val EXTRA_TEXT = "text"
        const val EXTRA_LABEL = "label"
        const val EXTRA_FROM = "from"
        const val EXTRA_ID = "id"
        const val EXTRA_DEVICE_ID = "device_id"
        const val EXTRA_DEVICE_STATUS = "device_status"

        private const val CHANNEL_SERVICE = "relay"
        private const val CHANNEL_PINS = "pins"
        private const val NOTIF_SERVICE = 1
        private const val NOTIF_PIN_BASE = 1000

        fun start(context: Context) {
            val intent = Intent(context, RelayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun refreshLocal(context: Context) {
            val intent = Intent(context, RelayService::class.java).setAction(ACTION_REFRESH_LOCAL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            RelayService.start(context)
        }
    }
}
