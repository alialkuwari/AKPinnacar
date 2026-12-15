package com.pinnacar.app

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
import com.pinnacar.crypto.Crypto
import com.pinnacar.crypto.PinPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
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
    private var syncLocalJob: Job? = null
    private val localMutex = Mutex()
    /** After HU Reject: next LAN pair-request gets 403 rejected (then cleared). */
    private val recentRejects = ConcurrentHashMap<String, Long>()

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
            ACTION_PUBLISH_PAIR_OK -> {
                promoteForeground()
                val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
                val label = intent.getStringExtra(EXTRA_FROM).orEmpty()
                if (deviceId.isNotBlank()) {
                    // onStartCommand is main-thread — ntfy POST must not run here.
                    scope.launch(Dispatchers.IO) {
                        publishPairOk(deviceId, label.ifBlank { deviceId }, viaNtfy = true)
                    }
                }
                if (listenJob?.isActive != true) startListening()
                return START_STICKY
            }
            ACTION_PUBLISH_BLOCKED -> {
                promoteForeground()
                val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
                val label = intent.getStringExtra(EXTRA_FROM).orEmpty()
                if (deviceId.isNotBlank()) {
                    scope.launch(Dispatchers.IO) {
                        publishBlockedNotice(deviceId, label.ifBlank { deviceId })
                    }
                }
                if (listenJob?.isActive != true) startListening()
                return START_STICKY
            }
            ACTION_PUBLISH_REJECTED -> {
                promoteForeground()
                val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
                val label = intent.getStringExtra(EXTRA_FROM).orEmpty()
                if (deviceId.isNotBlank()) {
                    markRecentReject(deviceId)
                    scope.launch(Dispatchers.IO) {
                        publishRejectedNotice(deviceId, label.ifBlank { deviceId })
                    }
                }
                if (listenJob?.isActive != true) startListening()
                return START_STICKY
            }
            ACTION_REFRESH_LOCAL, ACTION_RELOAD_CHANNEL -> {
                // Drop in-flight ntfy so mode/topic/key changes take effect immediately;
                // listen loop re-reads prefs on the next iteration.
                PinLog.i("service action=${intent.action} abortListen+syncLocal")
                reconnectNow.set(true)
                abortListenConnection()
                syncLocalServer()
                if (listenJob?.isActive != true) startListening()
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

    /**
     * Start/stop LAN TLS off the main thread. Cert generation and bind are slow;
     * running them in onStartCommand froze Settings radio clicks.
     */
    private fun syncLocalServer() {
        syncLocalJob?.cancel()
        syncLocalJob = scope.launch {
            localMutex.withLock {
                val previous = localServer
                localServer = null
                previous?.stop()
                ensureActive()
                val mode = prefs.deliveryMode
                val needLocal = mode == DeliveryMode.LOCAL || mode == DeliveryMode.AUTO
                if (!needLocal) return@withLock
                val bind = LanBind.resolve(this@RelayService) ?: return@withLock
                var started: LocalPinServer? = null
                try {
                    val material = LanCertFactory.ensure(this@RelayService, bind.ipv4)
                    ensureActive()
                    prefs.leafCertPin = material.leafSpkiSha256Hex
                    val server = LocalPinServer.create(
                        context = this@RelayService,
                        port = prefs.localPort,
                        bindHost = bind.ipv4,
                        material = material,
                        aesKey = prefs.keyBytes()
                    ) { body ->
                        ingestCiphertext(body, signalRevokeViaNtfy = false)
                    }
                    ensureActive()
                    server.start()
                    started = server
                    ensureActive()
                    localServer = server
                } catch (e: CancellationException) {
                    started?.stop()
                    throw e
                } catch (_: Exception) {
                    started?.stop()
                    localServer = null
                }
            }
        }
    }

    override fun onDestroy() {
        listenJob?.cancel()
        syncLocalJob?.cancel()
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
        ingestCiphertext(body, signalRevokeViaNtfy = true)
    }

    private fun ingestCiphertext(body: String, signalRevokeViaNtfy: Boolean): IngestResult {
        if (body.isBlank()) return IngestResult.DROPPED
        if (body.toByteArray(Charsets.UTF_8).size > Crypto.MAX_CIPHERTEXT_BYTES * 2) {
            return IngestResult.DROPPED
        }

        val payload = Crypto.decryptAndValidate(
            key = prefs.keyBytes(),
            ciphertextB64 = body,
            alreadySeen = { prefs.hasSeenId(it) }
        )
        if (payload == null) {
            PinLog.d("ingest drop: decrypt/validate failed (size=${body.length})")
            return IngestResult.DROPPED
        }

        prefs.markSeenId(payload.id)

        val deviceId = payload.deviceId.ifBlank { PinPayload.DEVICE_WEB }
        val label = payload.from.ifBlank { deviceId }

        // Control echoes from this HU — ignore.
        if (Crypto.isRevokedCommand(payload) ||
            Crypto.isBlockedCommand(payload) ||
            Crypto.isRejectedCommand(payload) ||
            Crypto.isAckCommand(payload) ||
            Crypto.isPongCommand(payload) ||
            Crypto.isPairOkCommand(payload)
        ) {
            PinLog.d("ingest ignore control echo text=${payload.text.take(24)}")
            return IngestResult.DROPPED
        }

        // Client Unpair: forget allowlist entry only (not denylist).
        if (Crypto.isUnpairCommand(payload)) {
            prefs.forgetDevice(deviceId)
            PinLog.i("ingest unpair → forget device=${PinLog.idPrefix(deviceId)}")
            sendBroadcast(
                Intent(ACTION_ALLOWLIST_CHANGED).setPackage(packageName)
            )
            return IngestResult.OK
        }

        if (prefs.isRevoked(deviceId)) {
            PinLog.i("ingest revoked drop device=${PinLog.idPrefix(deviceId)}")
            showRevokedNotification(label)
            if (signalRevokeViaNtfy && prefs.deliveryMode != DeliveryMode.LOCAL) {
                publishRevokedNotice(deviceId, label)
            }
            return IngestResult.REVOKED
        }

        // Connectivity probe — reply without touching allowlist.
        if (Crypto.isPingCommand(payload)) {
            PinLog.i("ingest ping → pong device=${PinLog.idPrefix(deviceId)}")
            if (signalRevokeViaNtfy && prefs.deliveryMode != DeliveryMode.LOCAL) {
                publishControlNotice(
                    Crypto.newPongPayload(payload.id, label, deviceId),
                    Crypto.NTFY_PONG_TITLE
                )
            }
            return IngestResult.PONG
        }

        // Pairing handshake: gate Share on the phone until HU Approves.
        if (Crypto.isPairRequestCommand(payload)) {
            return ingestPairRequest(payload, deviceId, label, signalRevokeViaNtfy)
        }

        val prior = prefs.deviceStatus(deviceId)
        PinLog.i(
            "ingest id=${payload.id.take(8)} device=${PinLog.idPrefix(deviceId)} " +
                "prior=${prior?.wire ?: "new"} foreground=${PinActivity.isInForeground}"
        )
        when (prior) {
            DeviceStatus.BLOCKED -> {
                PinLog.i("ingest blocked → notify device=${PinLog.idPrefix(deviceId)}")
                if (signalRevokeViaNtfy && prefs.deliveryMode != DeliveryMode.LOCAL) {
                    publishBlockedNotice(deviceId, label)
                }
                return IngestResult.BLOCKED
            }
            DeviceStatus.ALLOWED -> {
                deliverPin(payload, DeviceStatus.ALLOWED)
                publishAckIfNeeded(payload, deviceId, label, signalRevokeViaNtfy)
                return IngestResult.OK
            }
            DeviceStatus.PENDING -> {
                deliverPin(payload, DeviceStatus.PENDING)
                publishAckIfNeeded(payload, deviceId, label, signalRevokeViaNtfy)
                return IngestResult.OK
            }
            null -> {
                prefs.upsertDevice(deviceId, label, DeviceStatus.PENDING)
                PinLog.i("ingest new→pending device=${PinLog.idPrefix(deviceId)}")
                deliverPin(payload, DeviceStatus.PENDING)
                publishAckIfNeeded(payload, deviceId, label, signalRevokeViaNtfy)
                return IngestResult.OK
            }
        }
    }

    private fun ingestPairRequest(
        payload: PinPayload,
        deviceId: String,
        label: String,
        signalRevokeViaNtfy: Boolean
    ): IngestResult {
        val prior = prefs.deviceStatus(deviceId)
        PinLog.i(
            "ingest pair-request device=${PinLog.idPrefix(deviceId)} prior=${prior?.wire ?: "new"}"
        )
        if (takeRecentReject(deviceId)) {
            if (signalRevokeViaNtfy && prefs.deliveryMode != DeliveryMode.LOCAL) {
                publishRejectedNotice(deviceId, label)
            }
            return IngestResult.REJECTED
        }
        when (prior) {
            DeviceStatus.BLOCKED -> {
                if (signalRevokeViaNtfy && prefs.deliveryMode != DeliveryMode.LOCAL) {
                    publishBlockedNotice(deviceId, label)
                }
                return IngestResult.BLOCKED
            }
            DeviceStatus.ALLOWED -> {
                publishPairOk(deviceId, label, signalRevokeViaNtfy)
                return IngestResult.PAIR_OK
            }
            DeviceStatus.PENDING -> {
                deliverPin(payload, DeviceStatus.PENDING)
                return IngestResult.PENDING
            }
            null -> {
                prefs.upsertDevice(deviceId, label, DeviceStatus.PENDING)
                deliverPin(payload, DeviceStatus.PENDING)
                return IngestResult.PENDING
            }
        }
    }

    private fun markRecentReject(deviceId: String) {
        if (deviceId.isBlank()) return
        recentRejects[deviceId] = System.currentTimeMillis()
    }

    /**
     * Short window so an in-flight LOCAL poll can see REJECTED once.
     * Longer windows poison Retry Approve / re-scan after the phone already got the reject.
     */
    private fun takeRecentReject(deviceId: String): Boolean {
        val t = recentRejects.remove(deviceId) ?: return false
        return System.currentTimeMillis() - t < RECENT_REJECT_TTL_MS
    }

    private fun publishPairOk(deviceId: String, label: String, viaNtfy: Boolean) {
        if (!viaNtfy || prefs.deliveryMode == DeliveryMode.LOCAL) return
        publishControlNotice(
            Crypto.newPairOkPayload(label, deviceId),
            Crypto.NTFY_PAIR_OK_TITLE
        )
    }

    private fun publishAckIfNeeded(
        payload: PinPayload,
        deviceId: String,
        label: String,
        viaNtfy: Boolean
    ) {
        if (!viaNtfy || prefs.deliveryMode == DeliveryMode.LOCAL) return
        publishControlNotice(
            Crypto.newAckPayload(payload.id, label, deviceId),
            Crypto.NTFY_ACK_TITLE
        )
    }

    private fun showRevokedNotification(label: String) {
        val open = PendingIntent.getActivity(
            this, 0x52E1,
            Intent(this, PinActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_PINS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notification_revoked_device))
            .setContentText(getString(R.string.notification_revoked_device_text, label))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_REVOKED, n)
    }

    private fun publishRevokedNotice(deviceId: String, label: String) {
        publishControlNotice(
            Crypto.newRevokedPayload(label, deviceId),
            Crypto.NTFY_REVOKED_TITLE
        )
    }

    private fun publishBlockedNotice(deviceId: String, label: String) {
        if (prefs.deliveryMode == DeliveryMode.LOCAL) return
        publishControlNotice(
            Crypto.newBlockedPayload(label, deviceId),
            Crypto.NTFY_BLOCKED_TITLE
        )
    }

    private fun publishRejectedNotice(deviceId: String, label: String) {
        if (prefs.deliveryMode == DeliveryMode.LOCAL) return
        publishControlNotice(
            Crypto.newRejectedPayload(label, deviceId),
            Crypto.NTFY_REJECTED_TITLE
        )
    }

    private fun publishControlNotice(payload: PinPayload, title: String) {
        try {
            val body = Crypto.encrypt(prefs.keyBytes(), payload)
            val url = URL("${prefs.relayServer.trimEnd('/')}/${prefs.topic}")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3_000
                readTimeout = 5_000
                doOutput = true
                setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                setRequestProperty("Title", title)
            }
            java.io.OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val code = conn.responseCode
            conn.disconnect()
            PinLog.i(
                "publish control title=$title device=${PinLog.idPrefix(payload.deviceId)} http=$code"
            )
        } catch (e: Exception) {
            PinLog.w("publish control failed: ${e.javaClass.simpleName}")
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

        val uiUp = PinActivity.isInForeground
        PinLog.d(
            "deliver status=${deviceStatus.wire} device=${PinLog.idPrefix(deviceId)} " +
                "broadcast=1 uiUp=$uiUp"
        )
        if (uiUp) {
            // PinActivity receiver should paint the card. Still post a notification for PENDING
            // so a missed receiver registration cannot silently swallow the first Approve gate.
            if (deviceStatus == DeviceStatus.PENDING) {
                showPinNotification(payload, deviceStatus)
            }
            return
        }

        showPinNotification(payload, deviceStatus)
        // PENDING map pins: notification only (accidental QR spam).
        // Pairing handshake: bring Approve UI forward — the phone is actively waiting.
        val pairRequest = Crypto.isPairRequestCommand(payload)
        if (deviceStatus != DeviceStatus.PENDING || pairRequest) {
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
        val deviceId = payload.deviceId.ifBlank { PinPayload.DEVICE_WEB }
        val open = pinOpenIntent(payload, deviceStatus)
        val requestCode = if (deviceStatus == DeviceStatus.PENDING) {
            deviceId.hashCode() xor 0x51A1
        } else {
            payload.id.hashCode()
        }
        val pi = PendingIntent.getActivity(
            this, requestCode, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val who = payload.from.ifBlank { payload.deviceId }.ifBlank { getString(R.string.notification_unknown_device) }
        val title = if (deviceStatus == DeviceStatus.PENDING) {
            getString(R.string.notification_new_device, who)
        } else {
            payload.label.ifBlank { getString(R.string.notification_new_pin) }
        }
        val text = if (deviceStatus == DeviceStatus.PENDING) {
            getString(R.string.notification_tap_to_pair)
        } else if (payload.from.isNotBlank()) {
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
            // Phone retries pair-request with fresh ids; keep one alert per device.
            builder
                .setOnlyAlertOnce(true)
                .setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
        } else {
            builder
                .setDefaults(Notification.DEFAULT_ALL)
                .setFullScreenIntent(pi, true)
        }
        getSystemService(NotificationManager::class.java)
            .notify(pinNotificationId(deviceStatus, payload.id, deviceId), builder.build())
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
            .setContentTitle(HutIdentity.displayName(this))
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
        const val ACTION_PIN = "com.pinnacar.app.ACTION_PIN"
        /** Fired after client unpair revoke (or similar allowlist-only changes). */
        const val ACTION_ALLOWLIST_CHANGED = "com.pinnacar.app.ACTION_ALLOWLIST_CHANGED"
        const val ACTION_STOP = "com.pinnacar.app.ACTION_STOP"
        const val ACTION_REFRESH_LOCAL = "com.pinnacar.app.ACTION_REFRESH_LOCAL"
        /** After reset channel/app: abort ntfy long-poll and rebuild local server with new key. */
        const val ACTION_RELOAD_CHANNEL = "com.pinnacar.app.ACTION_RELOAD_CHANNEL"
        /** After HU Approve: notify waiting client (ntfy pair-ok). */
        const val ACTION_PUBLISH_PAIR_OK = "com.pinnacar.app.ACTION_PUBLISH_PAIR_OK"
        /** After HU Block: notify client (ntfy blocked). */
        const val ACTION_PUBLISH_BLOCKED = "com.pinnacar.app.ACTION_PUBLISH_BLOCKED"
        /** After HU Reject: notify client (ntfy rejected). */
        const val ACTION_PUBLISH_REJECTED = "com.pinnacar.app.ACTION_PUBLISH_REJECTED"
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
        /** Stable id space for PENDING pair / first-pin alerts (one per device). */
        private const val NOTIF_PENDING_BASE = 2000
        private const val NOTIF_REVOKED = 42
        /** Enough for 1–2 LOCAL polls; short enough that Retry Approve creates PENDING. */
        private const val RECENT_REJECT_TTL_MS = 8_000L

        /**
         * PENDING pair retries reuse one notification id per device so LAN/ntfy
         * re-posts replace instead of stacking. Allowed pins stay per-message.
         */
        internal fun pinNotificationId(
            deviceStatus: DeviceStatus,
            payloadId: String,
            deviceId: String
        ): Int {
            return if (deviceStatus == DeviceStatus.PENDING) {
                NOTIF_PENDING_BASE + (deviceId.hashCode() and 0xFFFF)
            } else {
                NOTIF_PIN_BASE + (payloadId.hashCode() and 0xFFFF)
            }
        }

        /** Drop the single PENDING alert for [deviceId] after Approve / Reject / Block. */
        fun cancelPendingDeviceNotification(context: Context, deviceId: String) {
            if (deviceId.isBlank()) return
            val id = pinNotificationId(DeviceStatus.PENDING, payloadId = "", deviceId = deviceId)
            context.getSystemService(NotificationManager::class.java).cancel(id)
        }

        fun start(context: Context) {
            val intent = Intent(context, RelayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun refreshLocal(context: Context) {
            startWithAction(context, ACTION_REFRESH_LOCAL)
        }

        /** Call after [Prefs.resetChannel] / [Prefs.resetApp] while the process stays alive. */
        fun reloadChannel(context: Context) {
            startWithAction(context, ACTION_RELOAD_CHANNEL)
        }

        /** After Approve: tell a waiting phone the deviceId is allowed. */
        fun publishPairOkAfterApprove(context: Context, deviceId: String, label: String) {
            val intent = Intent(context, RelayService::class.java)
                .setAction(ACTION_PUBLISH_PAIR_OK)
                .putExtra(EXTRA_DEVICE_ID, deviceId)
                .putExtra(EXTRA_FROM, label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** After Block: tell the phone this deviceId is refused. */
        fun publishBlockedAfterBlock(context: Context, deviceId: String, label: String) {
            val intent = Intent(context, RelayService::class.java)
                .setAction(ACTION_PUBLISH_BLOCKED)
                .putExtra(EXTRA_DEVICE_ID, deviceId)
                .putExtra(EXTRA_FROM, label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** After Reject: tell the phone Approve was declined this time. */
        fun publishRejectedAfterReject(context: Context, deviceId: String, label: String) {
            val intent = Intent(context, RelayService::class.java)
                .setAction(ACTION_PUBLISH_REJECTED)
                .putExtra(EXTRA_DEVICE_ID, deviceId)
                .putExtra(EXTRA_FROM, label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        private fun startWithAction(context: Context, action: String) {
            val intent = Intent(context, RelayService::class.java).setAction(action)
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
