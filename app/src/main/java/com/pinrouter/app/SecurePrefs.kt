package com.pinrouter.app

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

internal object SecurePrefs {
    fun open(context: Context, fileName: String): SharedPreferences {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            fileName,
            masterKeyAlias,
            context.applicationContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    /** Move a plaintext AES key into encrypted prefs once. */
    fun migrateKey(
        plain: SharedPreferences,
        secure: SharedPreferences,
        keyName: String
    ) {
        val existing = plain.getString(keyName, null) ?: return
        if (secure.contains(keyName)) {
            plain.edit().remove(keyName).apply()
            return
        }
        secure.edit().putString(keyName, existing).apply()
        plain.edit().remove(keyName).apply()
    }
}
