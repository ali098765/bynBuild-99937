package com.alad.nova

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the user's provider key with an AES key held by Android Keystore. */
internal object ApiKeyVault {
    private const val ALIAS = "alad_nova_gemini_key_v1"
    private const val PREF_KEY = "gemini_key_enc"
    private const val LEGACY_PREF_KEY = "gemini_key"

    fun load(prefs: SharedPreferences): String {
        val encrypted = prefs.getString(PREF_KEY, null)
        if (!encrypted.isNullOrBlank()) {
            return try {
                val payload = Base64.decode(encrypted, Base64.NO_WRAP)
                val ivSize = payload[0].toInt() and 0xff
                val iv = payload.copyOfRange(1, 1 + ivSize)
                val ciphertext = payload.copyOfRange(1 + ivSize, payload.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            } catch (_: Exception) { "" }
        }
        // One-time migration from the first prototype's unencrypted preference.
        val legacy = prefs.getString(LEGACY_PREF_KEY, "").orEmpty()
        if (legacy.isNotBlank()) save(prefs, legacy)
        return legacy
    }

    fun save(prefs: SharedPreferences, value: String) {
        if (value.isBlank()) {
            prefs.edit().remove(PREF_KEY).remove(LEGACY_PREF_KEY).apply()
            return
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val iv = cipher.iv
            val payload = byteArrayOf(iv.size.toByte()) + iv + encrypted
            prefs.edit().putString(PREF_KEY, Base64.encodeToString(payload, Base64.NO_WRAP)).remove(LEGACY_PREF_KEY).apply()
        } catch (_: Exception) {
            // Do not silently write the API key in plaintext if Keystore encryption fails.
            prefs.edit().remove(LEGACY_PREF_KEY).remove(PREF_KEY).apply()
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
