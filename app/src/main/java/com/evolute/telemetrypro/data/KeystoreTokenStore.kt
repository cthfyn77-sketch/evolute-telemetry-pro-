package com.evolute.telemetrypro.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM encrypted session; the AES key never leaves Android Keystore. */
class KeystoreTokenStore(context: Context) : TokenStore {
    private val appContext = context.applicationContext
    // Current 0.4.2 namespace and the original 0.4.1 namespace are both readable.
    private val prefs = appContext.getSharedPreferences("evolute_vehicle_session", Context.MODE_PRIVATE)
    private val legacyPrefs = appContext.getSharedPreferences("telemetry_pro_session", Context.MODE_PRIVATE)
    private val alias = "evolute_telemetry_pro_aes_key"

    private data class EncryptedSession(
        val preferences: SharedPreferences,
        val iv: String,
        val data: String
    )

    private fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw IOException("Ключ авторизации отсутствует")
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun readEncrypted(preferences: SharedPreferences): EncryptedSession? {
        val iv = preferences.getString("iv", null)
        val data = preferences.getString("data", null)
        if (iv == null && data == null) return null
        if (iv.isNullOrBlank() || data.isNullOrBlank()) {
            throw IOException("Хранилище авторизации повреждено")
        }
        return EncryptedSession(preferences, iv, data)
    }

    @Synchronized
    override fun get(): ApiClient.Tokens? {
        val stored = try {
            readEncrypted(prefs) ?: readEncrypted(legacyPrefs)
        } catch (error: IOException) {
            // If the current namespace is incomplete, try the 0.4.1 namespace
            // before declaring the only available session unreadable.
            runCatching { readEncrypted(legacyPrefs) }.getOrNull() ?: throw error
        } ?: return null

        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key(false),
                GCMParameterSpec(128, Base64.decode(stored.iv, Base64.NO_WRAP))
            )
            val json = JSONObject(
                String(cipher.doFinal(Base64.decode(stored.data, Base64.NO_WRAP)), Charsets.UTF_8)
            )
            val tokens = ApiClient.Tokens(
                json.getString("access"),
                json.getString("refresh"),
                json.optString("userId").takeIf { it.isNotBlank() },
                json.optString("userToken").takeIf { it.isNotBlank() },
                json.optString("widgetId").takeIf { it.isNotBlank() }
            )
            if (stored.preferences !== prefs) {
                val migrated = prefs.edit()
                    .putString("iv", stored.iv)
                    .putString("data", stored.data)
                    .commit()
                if (!migrated) throw IOException("Не удалось перенести сохранённую сессию")
            }
            tokens
        } catch (error: Exception) {
            if (error is IOException) throw error
            throw IOException("Не удалось прочитать защищённую сессию", error)
        }
    }

    @Synchronized
    override fun save(tokens: ApiClient.Tokens) {
        val json = JSONObject()
            .put("access", tokens.access)
            .put("refresh", tokens.refresh)
            .put("userId", tokens.userId)
            .put("userToken", tokens.userToken)
            .put("widgetId", tokens.widgetId)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val data = Base64.encodeToString(cipher.doFinal(json.toString().toByteArray()), Base64.NO_WRAP)
        val saved = prefs.edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("data", data)
            .commit()
        if (!saved) throw IOException("Не удалось сохранить сессию")
    }

    @Synchronized
    override fun clear() {
        prefs.edit().clear().commit()
        legacyPrefs.edit().clear().commit()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }
}
