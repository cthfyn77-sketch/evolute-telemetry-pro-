package com.evolute.telemetrypro.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.evolute.core.security.SafetyTokenReplayStore
import org.json.JSONArray
import java.io.IOException
import java.time.Instant
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted, persistent single-use token ledger. The AES key never leaves Android Keystore.
 * Entries are intentionally not pruned: deleting an expired entry could permit replay after
 * a device clock rollback.
 */
class KeystoreSafetyTokenReplayStore(context: Context) : SafetyTokenReplayStore {
    private val prefs = context.applicationContext.getSharedPreferences(
        "evolute_safety_token_replay", Context.MODE_PRIVATE
    )
    private val alias = "evolute_safety_token_replay_aes_key"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw IOException("Ключ защиты Safety Token отсутствует")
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

    private fun readEntries(): MutableMap<String, Long> {
        val iv = prefs.getString("iv", null)
        val data = prefs.getString("data", null)
        if (iv == null && data == null) return linkedMapOf()
        if (iv.isNullOrBlank() || data.isNullOrBlank()) {
            throw IOException("Реестр использованных Safety Token повреждён")
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key(false),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            )
            val json = JSONArray(String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8))
            buildMap {
                for (index in 0 until json.length()) {
                    val item = json.getJSONObject(index)
                    val tokenId = item.getString("id")
                    val expiry = item.getLong("expiresAt")
                    if (tokenId.isBlank() || containsKey(tokenId)) {
                        throw IOException("Реестр использованных Safety Token содержит конфликт")
                    }
                    put(tokenId, expiry)
                }
            }.toMutableMap()
        } catch (error: Exception) {
            throw IOException("Не удалось проверить защищённый реестр Safety Token", error)
        }
    }

    private fun writeEntries(entries: Map<String, Long>) {
        val json = JSONArray()
        entries.toSortedMap().forEach { (id, expiry) ->
            json.put(org.json.JSONObject().put("id", id).put("expiresAt", expiry))
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val encrypted = Base64.encodeToString(
            cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP
        )
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        if (!prefs.edit().putString("iv", iv).putString("data", encrypted).commit()) {
            throw IOException("Не удалось сохранить реестр использованных Safety Token")
        }
    }

    /**
     * All store instances in this Android process share one critical section.
     * An instance-local @Synchronized lock is insufficient: two verifier instances
     * could otherwise both read an empty ledger and accept the same single-use token.
     */
    override fun consumeOnce(tokenId: String, expiresAtUtc: Instant): Boolean = synchronized(processLock) {
        if (tokenId.isBlank()) throw IOException("Идентификатор Safety Token пуст")
        val entries = readEntries()
        if (entries.containsKey(tokenId)) return@synchronized false
        entries[tokenId] = expiresAtUtc.toEpochMilli()
        writeEntries(entries)
        true
    }

    private companion object {
        val processLock = Any()
    }
}
