package com.evolute.telemetrypro.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Stores plain, integrity-checked history archives in a user-selected SAF folder.
 * The selected tree URI is app-private metadata; the archive itself lives outside app storage.
 * Android revokes the persisted URI grant on uninstall, so the folder must be selected again
 * after reinstall. Existing archive files remain untouched.
 */
object ExternalHistoryBackupStore {
    private const val PREFS = "external_history_backup"
    private const val TREE_URI = "tree_uri"
    private const val LAST_BACKUP_AT = "last_backup_at"
    private const val LAST_ATTEMPT_AT = "last_attempt_at"
    private const val FILE_PREFIX = "evolute-history-"
    private const val FILE_SUFFIX = ".zip"
    private const val KEEP_GENERATIONS = 3
    private const val AUTOMATIC_INTERVAL_MS = 15L * 60L * 1000L
    private const val TEMP_FILE = "evolute_external_history_backup.zip"
    private val backupInProgress = AtomicBoolean(false)

    data class Result(val success: Boolean, val reasonCode: String, val fileName: String? = null)

    fun saveSelectedTree(context: Context, treeUri: Uri) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(TREE_URI, treeUri.toString())
            .putLong(LAST_BACKUP_AT, 0L)
            .apply()
    }

    fun selectedTree(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(TREE_URI, null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun createNow(context: Context, backupManager: SnapshotBackupManager): Result =
        create(context, backupManager, System.currentTimeMillis())

    /** Called after collection passes; rate-limited to avoid copying SQLite every poll. */
    fun maybeCreateAutomatic(context: Context, backupManager: SnapshotBackupManager, nowMs: Long = System.currentTimeMillis()): Result? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (selectedTree(context) == null) return null
        val lastAttempt = prefs.getLong(LAST_ATTEMPT_AT, 0L)
        if (nowMs - lastAttempt < AUTOMATIC_INTERVAL_MS) return null
        prefs.edit().putLong(LAST_ATTEMPT_AT, nowMs).apply()
        return create(context, backupManager, nowMs)
    }

    /**
     * On reinstall, restore the newest valid archive only when the newly-created database
     * has no history. A populated database is never overwritten by folder selection.
     * Corrupt newest generations are skipped in favour of older verified generations.
     */
    fun restoreLatestIfDatabaseEmpty(context: Context, backupManager: SnapshotBackupManager): Result? {
        val db = SnapshotDb.get(context).readableDatabase
        val historyTables = listOf("samples", "raw_observations", "trip_records", "charging_sessions", "operation_records", "operation_transitions", "audit_records", "quality_assessments", "update_install_states", "configuration_snapshots")
        val hasHistory = historyTables.any { table ->
            db.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
                cursor.moveToFirst() && cursor.getLong(0) > 0L
            }
        }
        if (hasHistory) return null

        val tree = selectedTree(context) ?: return Result(false, "BACKUP_FOLDER_NOT_SELECTED")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree)
        )
        val candidates = mutableListOf<Pair<String, Uri>>()
        context.contentResolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                if (idColumn < 0 || nameColumn < 0) continue
                val name = cursor.getString(nameColumn) ?: continue
                if (!name.startsWith(FILE_PREFIX) || !name.endsWith(FILE_SUFFIX)) continue
                val documentId = cursor.getString(idColumn) ?: continue
                candidates += name to DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            }
        } ?: return Result(false, "BACKUP_FOLDER_LIST_FAILED")

        val temp = File(context.cacheDir, "evolute_external_history_restore.zip")
        for ((name, uri) in candidates.sortedByDescending { it.first }) {
            try {
                temp.delete()
                val input = context.contentResolver.openInputStream(uri) ?: continue
                input.use { source ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > 512L * 1024L * 1024L) throw IOException("RESTORE_ARCHIVE_TOO_LARGE")
                            output.write(buffer, 0, count)
                        }
                    }
                }
                val restored = backupManager.restoreBackup(temp)
                if (restored.success) {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putLong(LAST_BACKUP_AT, System.currentTimeMillis())
                        .putLong(LAST_ATTEMPT_AT, System.currentTimeMillis())
                        .apply()
                    return Result(true, "RESTORE_COMPLETED", name)
                }
            } catch (_: Exception) {
                // Try the previous generation; restoreBackup guarantees failed archives
                // do not replace the current database.
            } finally {
                temp.delete()
            }
        }
        return Result(false, if (candidates.isEmpty()) "BACKUP_NOT_FOUND" else "NO_VALID_BACKUP_GENERATION")
    }

    private fun create(
        context: Context,
        backupManager: SnapshotBackupManager,
        nowMs: Long
    ): Result {
        val tree = selectedTree(context) ?: return Result(false, "BACKUP_FOLDER_NOT_SELECTED")
        if (!backupInProgress.compareAndSet(false, true)) return Result(false, "BACKUP_ALREADY_RUNNING")
        val temp = File(context.cacheDir, TEMP_FILE)
        var createdDocument: Uri? = null
        return try {
            temp.delete()
            val backup = backupManager.createBackup(temp)
            if (!backup.success) throw IOException(backup.reasonCode)
            val resolver = context.contentResolver
            val parentId = DocumentsContract.getTreeDocumentId(tree)
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
            val name = FILE_PREFIX + java.time.Instant.ofEpochMilli(nowMs)
                .toString().replace(":", "").replace("-", "") + FILE_SUFFIX
            val documentUri = DocumentsContract.createDocument(
                resolver, parent, "application/zip", name
            ) ?: throw IOException("BACKUP_DOCUMENT_CREATE_FAILED")
            createdDocument = documentUri
            val output = resolver.openOutputStream(documentUri, "w")
                ?: throw IOException("BACKUP_DOCUMENT_OPEN_FAILED")
            FileInputStream(temp).use { input ->
                output.use { destination -> input.copyTo(destination); destination.flush() }
            }
            pruneOldGenerations(resolver, tree)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(LAST_BACKUP_AT, nowMs)
                .putLong(LAST_ATTEMPT_AT, nowMs)
                .apply()
            Result(true, "BACKUP_SAVED", name)
        } catch (error: Exception) {
            createdDocument?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
            Result(false, error.message?.take(100) ?: "BACKUP_EXPORT_FAILED")
        } finally {
            temp.delete()
            backupInProgress.set(false)
        }
    }

    private fun pruneOldGenerations(resolver: ContentResolver, tree: Uri) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree)
        )
        val candidates = mutableListOf<Pair<String, Uri>>()
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                if (idColumn < 0 || nameColumn < 0) continue
                val name = cursor.getString(nameColumn) ?: continue
                if (!name.startsWith(FILE_PREFIX) || !name.endsWith(FILE_SUFFIX)) continue
                val documentId = cursor.getString(idColumn) ?: continue
                candidates += name to DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            }
        } ?: throw IOException("BACKUP_FOLDER_LIST_FAILED")
        candidates.sortedByDescending { it.first }.drop(KEEP_GENERATIONS).forEach { (_, uri) ->
            // Pruning only touches files created by this backup implementation.
            DocumentsContract.deleteDocument(resolver, uri)
        }
    }
}
