package com.pinnacar.send

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.Build
import android.provider.Settings

/** Prefer the same name the system uses for Bluetooth / device identity. */
object DeviceName {
    fun resolve(context: Context): String {
        bluetoothName()?.let { return it }
        settingsDeviceName(context)?.let { return it }
        return Build.MODEL.trim().ifBlank { "Android" }
    }

    private fun bluetoothName(): String? {
        return try {
            @Suppress("DEPRECATION")
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return null
            adapter.name?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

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
