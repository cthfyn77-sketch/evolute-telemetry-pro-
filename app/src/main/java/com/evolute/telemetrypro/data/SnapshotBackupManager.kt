package com.evolute.telemetrypro.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupOperationResult(
    val success: Boolean,
    val reasonCode: String,
    val schemaVersion: Int? = null,
    val sha256: String? = null
)

/**
 * Database-only backup. Authentication preferences and Android Keystore keys are never exported.
 * Restore validates the archive, digest, schema and SQLite integrity before an atomic file swap.
 */
class SnapshotBackupManager(
    context: Context,
    private val clock: () -> Instant = Instant::now
) {
    private val appContext = context.applicationContext
    private val databaseFile = appContext.getDatabasePath("evolute_telemetry_pro.sqlite")

    @Synchronized
    fun createBackup(destination: File): BackupOperationResult {
        val outputFile = destination.absoluteFile
        val temp = File(outputFile.parentFile ?: appContext.cacheDir, outputFile.name + ".tmp")
        return try {
            outputFile.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw IOException("BACKUP_DIRECTORY_CREATE_FAILED") }
            if (outputFile.exists()) throw IOException("BACKUP_DESTINATION_EXISTS")
            val helper = SnapshotDb.get(appContext)
            if (!helper.verifyAuditIntegrity()) throw IOException("BACKUP_AUDIT_CHAIN_INVALID")
            helper.writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { while (it.moveToNext()) Unit }
            helper.closeForMaintenance()
            if (!databaseFile.isFile) throw IOException("BACKUP_DATABASE_MISSING")
            if (databaseFile.length() > MAX_BACKUP_BYTES) throw IOException("BACKUP_DATABASE_TOO_LARGE")
            validateDatabase(databaseFile, SnapshotDb.SCHEMA_VERSION)
            val digest = sha256(databaseFile)
            if (temp.exists() && !temp.delete()) throw IOException("BACKUP_TEMP_DELETE_FAILED")
            ZipOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { zip ->
                val manifest = JSONObject()
                    .put("formatVersion", FORMAT_VERSION)
                    .put("schemaVersion", SnapshotDb.SCHEMA_VERSION)
                    .put("createdAtUtc", clock().toString())
                    .put("sha256", digest)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
                zip.write(manifest)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(DATABASE_ENTRY))
                FileInputStream(databaseFile).use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
            if (!temp.renameTo(outputFile)) throw IOException("BACKUP_ATOMIC_RENAME_FAILED")
            BackupOperationResult(true, "BACKUP_CREATED", SnapshotDb.SCHEMA_VERSION, digest)
        } catch (error: Exception) {
            temp.delete()
            BackupOperationResult(false, error.message?.take(100) ?: "BACKUP_CREATE_FAILED")
        }
    }

    @Synchronized
    fun restoreBackup(backup: File): BackupOperationResult {
        val stage = File(appContext.cacheDir, "evolute_restore_stage.sqlite")
        val replacement = File(databaseFile.parentFile, databaseFile.name + ".restore")
        val rollback = File(databaseFile.parentFile, databaseFile.name + ".rollback")
        return try {
            if (!backup.isFile || backup.length() <= 0L || backup.length() > MAX_BACKUP_BYTES) {
                throw IOException("RESTORE_ARCHIVE_INVALID")
            }
            stage.delete()
            var manifestBytes: ByteArray? = null
            var databaseFound = false
            var totalDatabaseBytes = 0L
            ZipInputStream(BufferedInputStream(FileInputStream(backup))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when (entry.name) {
                        MANIFEST_ENTRY -> {
                            if (manifestBytes != null) throw IOException("RESTORE_DUPLICATE_MANIFEST")
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(4096)
                            var total = 0
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > MAX_MANIFEST_BYTES) throw IOException("RESTORE_MANIFEST_TOO_LARGE")
                                output.write(buffer, 0, count)
                            }
                            manifestBytes = output.toByteArray()
                        }
                        DATABASE_ENTRY -> {
                            if (databaseFound) throw IOException("RESTORE_DUPLICATE_DATABASE")
                            databaseFound = true
                            FileOutputStream(stage).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = zip.read(buffer)
                                    if (count < 0) break
                                    totalDatabaseBytes += count
                                    if (totalDatabaseBytes > MAX_BACKUP_BYTES) throw IOException("RESTORE_DATABASE_TOO_LARGE")
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        else -> throw IOException("RESTORE_UNEXPECTED_ARCHIVE_ENTRY")
                    }
                    zip.closeEntry()
                }
            }
            val manifestText = manifestBytes?.toString(Charsets.UTF_8)
                ?: throw IOException("RESTORE_MANIFEST_MISSING")
            if (!databaseFound || !stage.isFile || stage.length() == 0L) {
                throw IOException("RESTORE_DATABASE_MISSING")
            }
            val manifest = JSONObject(manifestText)
            if (manifest.optInt("formatVersion", -1) != FORMAT_VERSION) {
                throw IOException("RESTORE_FORMAT_UNSUPPORTED")
            }
            val schema = manifest.optInt("schemaVersion", -1)
            if (schema != SnapshotDb.SCHEMA_VERSION) throw IOException("RESTORE_SCHEMA_UNSUPPORTED")
            val expectedDigest = manifest.optString("sha256")
            val actualDigest = sha256(stage)
            if (!constantTimeEquals(expectedDigest, actualDigest)) throw IOException("RESTORE_DIGEST_MISMATCH")
            validateDatabase(stage, schema)

            databaseFile.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw IOException("RESTORE_DIRECTORY_CREATE_FAILED") }
            replacement.delete()
            rollback.delete()
            FileInputStream(stage).use { input -> FileOutputStream(replacement).use { output -> input.copyTo(output) } }
            SnapshotDb.get(appContext).closeForMaintenance()
            deleteSidecars(databaseFile)
            if (databaseFile.exists() && !databaseFile.renameTo(rollback)) {
                throw IOException("RESTORE_ROLLBACK_PREPARE_FAILED")
            }
            if (!replacement.renameTo(databaseFile)) {
                if (rollback.exists()) rollback.renameTo(databaseFile)
                throw IOException("RESTORE_ATOMIC_SWAP_FAILED")
            }
            try {
                validateDatabase(databaseFile, schema)
                if (!SnapshotDb.get(appContext).verifyAuditIntegrity()) {
                    throw IOException("RESTORE_AUDIT_CHAIN_INVALID")
                }
                rollback.delete()
                BackupOperationResult(true, "RESTORE_COMPLETED", schema, actualDigest)
            } catch (error: Exception) {
                databaseFile.delete()
                if (rollback.exists()) rollback.renameTo(databaseFile)
                throw IOException("RESTORE_POST_SWAP_VALIDATION_FAILED", error)
            }
        } catch (error: Exception) {
            runCatching { SnapshotDb.get(appContext).closeForMaintenance() }
            replacement.delete()
            if (!databaseFile.exists() && rollback.exists()) rollback.renameTo(databaseFile)
            BackupOperationResult(false, error.message?.take(100) ?: "RESTORE_FAILED")
        } finally {
            stage.delete()
        }
    }

    private fun validateDatabase(file: File, expectedSchema: Int) {
        val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        db.use {
            val integrity = it.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else "missing"
            }
            if (integrity != "ok") throw IOException("RESTORE_SQLITE_INTEGRITY_FAILED")
            val schema = it.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else -1
            }
            if (schema != expectedSchema) throw IOException("RESTORE_SQLITE_SCHEMA_MISMATCH")
        }
    }

    private fun deleteSidecars(file: File) {
        File(file.absolutePath + "-wal").delete()
        File(file.absolutePath + "-shm").delete()
        File(file.absolutePath + "-journal").delete()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun constantTimeEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(
            expected.lowercase().toByteArray(Charsets.US_ASCII),
            actual.lowercase().toByteArray(Charsets.US_ASCII)
        )

    private companion object {
        const val FORMAT_VERSION = 1
        const val MANIFEST_ENTRY = "manifest.json"
        const val DATABASE_ENTRY = "database.sqlite"
        const val MAX_BACKUP_BYTES = 512L * 1024L * 1024L
        const val MAX_MANIFEST_BYTES = 16 * 1024
    }
}
