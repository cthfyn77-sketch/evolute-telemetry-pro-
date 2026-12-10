package com.evolute.telemetrypro.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import com.evolute.core.security.SafetyTokenReplayStore
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted, persistent single-use token ledger. The AES key never leaves Android Keystore.
 * A kernel file lock serializes read/modify/write across Android processes; AtomicFile protects
 * the ledger from torn writes. Entries are intentionally not pruned because clock rollback
 * must not make an expired single-use token replayable.
 */
class KeystoreSafetyTokenReplayStore(context: Context) : SafetyTokenReplayStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(
        "evolute_safety_token_replay", Context.MODE_PRIVATE
    )
    private val ledgerFile = AtomicFile(File(appContext.filesDir, "safety_token_replay.enc"))
    private val lockFile = File(appContext.filesDir, "safety_token_replay.lock")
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

    private fun decrypt(iv: String, data: String): MutableMap<String, Long> = try {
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

    private fun encrypt(entries: Map<String, Long>): ByteArray {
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
        return org.json.JSONObject()
            .put("iv", iv)
            .put("data", encrypted)
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    private fun writeLedger(entries: Map<String, Long>) {
        var stream: java.io.FileOutputStream? = null
        try {
            stream = ledgerFile.startWrite()
            stream.write(encrypt(entries))
            stream.fd.sync()
            ledgerFile.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) ledgerFile.failWrite(stream)
            throw IOException("Не удалось сохранить защищённый реестр Safety Token", error)
        }
    }

    /** Must be called while holding the cross-process lock. */
    private fun readEntriesLocked(): MutableMap<String, Long> {
        if (ledgerFile.baseFile.exists()) {
            val root = try {
                org.json.JSONObject(String(ledgerFile.openRead().use { it.readBytes() }, Charsets.UTF_8))
            } catch (error: Exception) {
                throw IOException("Файл реестра использованных Safety Token повреждён", error)
            }
            val iv = root.optString("iv")
            val data = root.optString("data")
            if (iv.isBlank() || data.isBlank()) {
                throw IOException("Файл реестра использованных Safety Token повреждён")
            }
            return decrypt(iv, data)
        }

        // One-time migration from the previous SharedPreferences ledger. The file lock
        // ensures only one process can migrate; once the encrypted file exists it is canonical.
        val iv = prefs.getString("iv", null)
        val data = prefs.getString("data", null)
        if (iv == null && data == null) return linkedMapOf()
        if (iv.isNullOrBlank() || data.isNullOrBlank()) {
            throw IOException("Старый реестр использованных Safety Token повреждён")
        }
        val migrated = decrypt(iv, data)
        writeLedger(migrated)
        // The encrypted AtomicFile is authoritative now. Failure to clear the legacy copy
        // cannot weaken replay protection; future reads never consult it while the file exists.
        prefs.edit().remove("iv").remove("data").commit()
        return migrated
    }

    private fun <T> withLedgerLock(block: () -> T): T = synchronized(processLock) {
        if (!lockFile.exists() && !lockFile.createNewFile() && !lockFile.exists()) {
            throw IOException("Не удалось создать блокировку реестра Safety Token")
        }
        RandomAccessFile(lockFile, "rw").use { lockHandle ->
            lockHandle.channel.lock().use { block() }
        }
    }

    override fun consumeOnce(tokenId: String, expiresAtUtc: Instant): Boolean =
        withLedgerLock {
            if (tokenId.isBlank()) throw IOException("Идентификатор Safety Token пуст")
            val entries = readEntriesLocked()
            if (entries.containsKey(tokenId)) return@withLedgerLock false
            entries[tokenId] = expiresAtUtc.toEpochMilli()
            writeLedger(entries)
            true
        }

    private companion object {
        // Avoid OverlappingFileLockException between instances in the same process;
        // FileChannel.lock() supplies the additional inter-process exclusion.
        val processLock = Any()
    }
}
