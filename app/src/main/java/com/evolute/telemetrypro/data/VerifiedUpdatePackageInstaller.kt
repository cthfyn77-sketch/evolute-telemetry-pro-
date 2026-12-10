package com.evolute.telemetrypro.data

import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageInstaller
import com.evolute.core.contracts.CoreError
import com.evolute.core.contracts.CoreErrorCode
import com.evolute.core.contracts.CoreResult
import com.evolute.core.update.UpdateCandidate
import com.evolute.core.update.UpdateCoordinator
import com.evolute.core.update.UpdateState
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Minimal port around PackageInstaller.Session so the byte-for-byte handoff can
 * be tested without invoking Android's package installation UI.
 */
interface UpdatePackageInstallSession : AutoCloseable {
    val sessionId: Int
    fun openWrite(name: String, offsetBytes: Long, lengthBytes: Long): OutputStream
    fun fsync(output: OutputStream)
    fun commit()
    fun abandon()
}

fun interface UpdatePackageInstallSessionFactory {
    fun create(packageName: String, packageSizeBytes: Long): UpdatePackageInstallSession
}

/**
 * Streams the APK into the PackageInstaller session while hashing the exact
 * bytes written. Commit is impossible unless those bytes match the signed
 * candidate digest and the update signature/compatibility checks pass.
 */
class VerifiedUpdatePackageInstaller(
    private val packageName: String,
    private val coordinator: UpdateCoordinator,
    private val sessionFactory: UpdatePackageInstallSessionFactory,
    private val persistState: (UpdateCandidate, UpdateState, String?) -> Boolean = { _, _, _ -> false }
) {
    fun submit(
        candidate: UpdateCandidate,
        packageFile: File,
        componentVersions: Map<String, String>,
        contractVersions: Map<String, String>
    ): CoreResult<String> {
        if (packageName.isBlank() || !packageFile.isFile || packageFile.length() <= 0L) {
            return CoreResult.Rejected(CoreError(CoreErrorCode.VALIDATION_ERROR, "UPDATE_PACKAGE_FILE_INVALID"))
        }

        var session: UpdatePackageInstallSession? = null
        var applyingStarted = false
        try {
            val expectedSize = packageFile.length()
            session = sessionFactory.create(packageName, expectedSize)
            val digest = MessageDigest.getInstance("SHA-256")
            var bytesWritten = 0L

            packageFile.inputStream().use { input ->
                val output = session.openWrite("base.apk", 0L, expectedSize)
                try {
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        bytesWritten += count
                    }
                    session.fsync(output)
                } finally {
                    output.close()
                }
            }

            val actualDigest = digest.digest().toLowerHex()
            if (bytesWritten != expectedSize ||
                !actualDigest.equals(candidate.packageDigest, ignoreCase = true)
            ) {
                session.abandon()
                return CoreResult.Rejected(
                    CoreError(CoreErrorCode.INTEGRITY_ERROR, "UPDATE_PACKAGE_DIGEST_MISMATCH")
                )
            }

            val inspected = coordinator.inspect(candidate, componentVersions, contractVersions)
            if (inspected.state != UpdateState.READY_TO_APPLY) {
                session.abandon()
                return CoreResult.Rejected(
                    CoreError(
                        CoreErrorCode.INTEGRITY_ERROR,
                        inspected.reasonCode ?: "UPDATE_NOT_READY"
                    )
                )
            }

            val applying = coordinator.markApplying(candidate.version)
            if (applying.state != UpdateState.APPLYING) {
                session.abandon()
                return CoreResult.Rejected(
                    CoreError(CoreErrorCode.CONFLICT, applying.reasonCode ?: "UPDATE_STATE_CONFLICT")
                )
            }
            applyingStarted = true
            if (!persistState(candidate, UpdateState.APPLYING, null)) {
                session.abandon()
                coordinator.completeInstallation(
                    candidate.version,
                    applied = false,
                    reasonCode = "UPDATE_INSTALL_STATE_PERSIST_FAILED"
                )
                return CoreResult.Rejected(
                    CoreError(CoreErrorCode.INTEGRITY_ERROR, "UPDATE_INSTALL_STATE_PERSIST_FAILED")
                )
            }
            session.commit()
            return CoreResult.Pending("android-package-installer:${session.sessionId}")
        } catch (_: Exception) {
            if (applyingStarted) {
                runCatching { persistState(candidate, UpdateState.REJECTED, "UPDATE_INSTALL_HANDOFF_FAILED") }
                runCatching {
                    coordinator.completeInstallation(
                        candidate.version,
                        applied = false,
                        reasonCode = "UPDATE_INSTALL_HANDOFF_FAILED"
                    )
                }
            }
            runCatching { session?.abandon() }
            return CoreResult.Failure(
                CoreError(CoreErrorCode.INTERNAL_ERROR, "UPDATE_INSTALL_HANDOFF_FAILED")
            )
        } finally {
            runCatching { session?.close() }
        }
    }

    private fun ByteArray.toLowerHex(): String =
        joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 32 * 1024
    }
}

/** Production adapter; the caller supplies the PendingIntent-backed result sender. */
class AndroidUpdatePackageInstallSessionFactory(
    context: Context,
    private val statusReceiver: IntentSender
) : UpdatePackageInstallSessionFactory {
    private val packageInstaller = context.applicationContext.packageManager.packageInstaller

    override fun create(packageName: String, packageSizeBytes: Long): UpdatePackageInstallSession {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(packageName)
        params.setSize(packageSizeBytes)
        val sessionId = packageInstaller.createSession(params)
        val session = try {
            packageInstaller.openSession(sessionId)
        } catch (error: Exception) {
            runCatching { packageInstaller.abandonSession(sessionId) }
            throw error
        }
        return AndroidUpdatePackageInstallSession(sessionId, session, statusReceiver)
    }
}

private class AndroidUpdatePackageInstallSession(
    override val sessionId: Int,
    private val session: PackageInstaller.Session,
    private val statusReceiver: IntentSender
) : UpdatePackageInstallSession {
    override fun openWrite(name: String, offsetBytes: Long, lengthBytes: Long): OutputStream =
        session.openWrite(name, offsetBytes, lengthBytes)

    override fun fsync(output: OutputStream) = session.fsync(output)

    override fun commit() = session.commit(statusReceiver)

    override fun abandon() = session.abandon()

    override fun close() = session.close()
}
