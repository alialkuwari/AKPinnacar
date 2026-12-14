package com.pinnacar.send

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Hide the system Share target while unpaired.
 *
 * Matches AOSP Email / CommonsWare guidance: do not advertise ACTION_SEND handlers
 * until the app can fulfill them. Manifest ships ShareActivity disabled; pair enables it.
 */
object ShareTarget {
    fun sync(context: Context, paired: Boolean) {
        val pm = context.packageManager
        val component = ComponentName(context, ShareActivity::class.java)
        val desired = if (paired) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        if (pm.getComponentEnabledSetting(component) == desired) return
        pm.setComponentEnabledSetting(component, desired, PackageManager.DONT_KILL_APP)
    }
}
