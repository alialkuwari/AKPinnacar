package com.pinnacar.send

import android.app.Application
import android.content.Context

class SendApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        // Emulator dual-stack often hits ntfy rate limits on IPv6 while IPv4 is fine.
        System.setProperty("java.net.preferIPv4Stack", "true")
        ShareTarget.sync(this, Prefs(this).isPaired)
    }
}
