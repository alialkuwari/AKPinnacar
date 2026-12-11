package com.pinrouter.send

import android.app.Application
import android.content.Context

class SendApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.wrap(base))
    }
}
