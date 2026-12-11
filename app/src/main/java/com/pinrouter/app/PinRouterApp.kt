package com.pinrouter.app

import android.app.Application
import android.content.Context

class PinRouterApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.wrap(base))
    }
}
