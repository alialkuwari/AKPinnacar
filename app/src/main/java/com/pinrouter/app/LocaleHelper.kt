package com.pinrouter.app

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
        val locale = localeFor(tag) ?: return context
        Locale.setDefault(locale)
        val config = Configuration(context.resources.configuration)
        config.setLocales(LocaleList(locale))
        config.setLayoutDirection(locale)
        return context.createConfigurationContext(config)
    }

    fun localeFor(tag: String): Locale? = when (tag) {
        EN -> Locale.ENGLISH
        AR -> Locale.forLanguageTag("ar")
        else -> null
    }

    /** Safe during Application.attachBaseContext (no applicationContext). */
    fun storedLanguage(context: Context): String {
        val prefs = context.getSharedPreferences(Prefs.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(Prefs.KEY_LANG, SYSTEM) ?: SYSTEM
    }

    /** True when effective UI language is Arabic (forced or system). */
    fun isRtl(context: Context): Boolean {
        val tag = storedLanguage(context)
        val locale = when (tag) {
            AR -> Locale.forLanguageTag("ar")
            EN -> Locale.ENGLISH
            else -> context.resources.configuration.locales[0]
        }
        return locale.language == "ar" ||
            android.util.LayoutDirection.RTL ==
            android.text.TextUtils.getLayoutDirectionFromLocale(locale)
    }
}
