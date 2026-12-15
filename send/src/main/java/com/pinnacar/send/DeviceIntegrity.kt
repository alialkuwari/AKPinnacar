package com.pinnacar.send

import android.content.Context
import android.util.Base64
import android.util.Log
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Tasks
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Soft Play Integrity probe before pairing.
 *
 * Fail-open always: sideload, emulator, and missing Play Services must not block pairing.
 * A successful token proves Play answered for this install; full verdict decode needs a
 * Google Cloud project + server verify (not wired — HU has no cloud backend).
 */
object DeviceIntegrity {
    private const val TAG = "PinnacarSend"

    enum class Status {
        /** Play returned an integrity token for our nonce. */
        TOKEN_OK,
        /** Play Services missing / outdated — expected on some emulators. */
        UNAVAILABLE,
        /** Request failed (sideload, network, etc.) — pairing continues. */
        FAIL_OPEN
    }

    /**
     * Blocking call — run only on a background thread.
     * [nonceMaterial] should include phoneDeviceId + topic so tokens are not reusable junk.
     */
    fun warmCheck(context: Context, nonceMaterial: String): Status {
        val app = context.applicationContext
        val gms = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app)
        if (gms != ConnectionResult.SUCCESS) {
            Log.i(TAG, "integrity unavailable gms=$gms")
            return Status.UNAVAILABLE
        }
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(nonceMaterial.toByteArray(Charsets.UTF_8))
            // Play requires URL-safe Base64, 16–500 chars.
            val nonce = Base64.encodeToString(
                digest,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val manager = IntegrityManagerFactory.create(app)
            val task = manager.requestIntegrityToken(
                IntegrityTokenRequest.builder().setNonce(nonce).build()
            )
            Tasks.await(task, 8, TimeUnit.SECONDS)
            val token = task.result?.token().orEmpty()
            if (token.isBlank()) Status.FAIL_OPEN else Status.TOKEN_OK
        } catch (e: Exception) {
            Log.i(TAG, "integrity fail-open: ${e.javaClass.simpleName}")
            Status.FAIL_OPEN
        }
    }
}
