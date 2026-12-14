package com.pinnacar.app

import android.content.Context
import android.os.Build
import android.provider.Settings

/** Head-unit identity for the launcher/UI title (model / system device name). */
object HutIdentity {
    fun carModel(context: Context): String {
        settingsDeviceName(context)?.let { return it }
        return Build.MODEL.trim().ifBlank { "HU" }
    }

    fun displayName(context: Context): String =
        context.getString(R.string.app_name_with_model, carModel(context))

    private fun settingsDeviceName(context: Context): String? {
        return try {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }
}
