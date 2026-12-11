package com.pinrouter.send

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale

object LocaleHelper {
    const val SYSTEM = "system"
    const val EN = "en"
    const val AR = "ar"

    fun wrap(context: Context): Context {
        val tag = storedLanguage(context)
        if (tag == SYSTEM) return context
        val locale = when (tag) {
            EN -> Locale.ENGLISH
            AR -> Locale.forLanguageTag("ar")
            else -> return context
        }
        Locale.setDefault(locale)
        val config = Configuration(context.resources.configuration)
        config.setLocales(LocaleList(locale))
        config.setLayoutDirection(locale)
        return context.createConfigurationContext(config)
    }

    /** Safe during Application.attachBaseContext (no applicationContext). */
    fun storedLanguage(context: Context): String {
        val prefs = context.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(Prefs.KEY_LANG, SYSTEM) ?: SYSTEM
    }
}
