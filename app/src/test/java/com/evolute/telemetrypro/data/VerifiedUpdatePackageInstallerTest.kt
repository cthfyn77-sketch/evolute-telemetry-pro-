package com.evolute.telemetrypro.data

import com.evolute.core.compatibility.CompatibilityChecker
import com.evolute.core.contracts.CoreResult
import com.evolute.core.update.UpdateCandidate
import com.evolute.core.update.UpdateCoordinator
import com.evolute.core.update.UpdateSignatureStatus
import com.evolute.core.update.UpdateSignatureVerifier
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedUpdatePackageInstallerTest {
    private class FakeSession(override val sessionId: Int = 42) : UpdatePackageInstallSession {
        val stagedBytes = ByteArrayOutputStream()
        var committed = false
        var failCommit = false
        var abandoned = false
        var closed = false

        override fun openWrite(name: String, offsetBytes: Long, lengthBytes: Long): OutputStream {
            assertEquals("base.apk", name)
            assertEquals(0L, offsetBytes)
            assertTrue(lengthBytes > 0L)
            return stagedBytes
        }

        override fun fsync(output: OutputStream) = Unit
        override fun commit() {
            if (failCommit) error("test commit failure")
            committed = true
        }
        override fun abandon() { abandoned = true }
        override fun close() { closed = true }
    }

    private class FakeSessionFactory(val session: FakeSession = FakeSession()) :
        UpdatePackageInstallSessionFactory {
        var requestedPackageName: String? = null
        var requestedSize: Long? = null

        override fun create(packageName: String, packageSizeBytes: Long): UpdatePackageInstallSession {
            requestedPackageName = packageName
            requestedSize = packageSizeBytes
            return session
        }
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun buildCandidate(bytes: ByteArray) = UpdateCandidate(
        version = "0.4.2",
        packageDigest = digest(bytes),
        signature = byteArrayOf(1),
        requirements = emptyList()
    )

    private fun writePackage(bytes: ByteArray): File =
        File.createTempFile("verified-update-", ".apk").apply { writeBytes(bytes) }

    @Test
    fun commitsOnlyTheExactBytesWhoseDigestMatchesTheSignedCandidate() {
        val bytes = "test apk bytes".toByteArray()
        val candidate = buildCandidate(bytes)
        val file = writePackage(bytes)
        val factory = FakeSessionFactory()
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            UpdateSignatureVerifier { UpdateSignatureStatus.VERIFIED }
        )

        try {
            val result = VerifiedUpdatePackageInstaller(
                "com.example.app",
                coordinator,
                factory,
                persistState = { _, _, _ -> true }
            ).submit(candidate, file, emptyMap(), emptyMap())

            assertTrue(result is CoreResult.Pending)
            assertEquals("android-package-installer:42", (result as CoreResult.Pending).operationId)
            assertArrayEquals(bytes, factory.session.stagedBytes.toByteArray())
            assertEquals("com.example.app", factory.requestedPackageName)
            assertEquals(bytes.size.toLong(), factory.requestedSize)
            assertTrue(factory.session.committed)
            assertFalse(factory.session.abandoned)
            assertTrue(factory.session.closed)
            assertEquals(com.evolute.core.update.UpdateState.APPLYING, coordinator.snapshot().state)
            assertEquals(
                com.evolute.core.update.UpdateState.APPLIED,
                coordinator.completeInstallation(candidate.version, applied = true).state
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun abandonsSessionWhenStagedBytesDoNotMatchSignedDigest() {
        val signedBytes = "signed package".toByteArray()
        val downloadedBytes = "changed package".toByteArray()
        val candidate = buildCandidate(signedBytes)
        val file = writePackage(downloadedBytes)
        val factory = FakeSessionFactory()
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            UpdateSignatureVerifier { UpdateSignatureStatus.VERIFIED }
        )

        try {
            val result = VerifiedUpdatePackageInstaller(
                "com.example.app",
                coordinator,
                factory,
                persistState = { _, _, _ -> true }
            ).submit(candidate, file, emptyMap(), emptyMap())

            assertTrue(result is CoreResult.Rejected)
            assertFalse(factory.session.committed)
            assertTrue(factory.session.abandoned)
            assertTrue(factory.session.closed)
        } finally {
            file.delete()
        }
    }

    @Test
    fun abandonsStagedPackageWhenReleaseSignatureIsInvalid() {
        val bytes = "test apk bytes".toByteArray()
        val candidate = buildCandidate(bytes)
        val file = writePackage(bytes)
        val factory = FakeSessionFactory()
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            UpdateSignatureVerifier { UpdateSignatureStatus.INVALID }
        )

        try {
            val result = VerifiedUpdatePackageInstaller("com.example.app", coordinator, factory)
                .submit(candidate, file, emptyMap(), emptyMap())

            assertTrue(result is CoreResult.Rejected)
            assertEquals("UPDATE_SIGNATURE_INVALID", (result as CoreResult.Rejected).error.messageCode)
            assertFalse(factory.session.committed)
            assertTrue(factory.session.abandoned)
        } finally {
            file.delete()
        }
    }


    @Test
    fun refusesPackageInstallerCommitWhenDurableStateCannotBeSaved() {
        val bytes = "test apk bytes".toByteArray()
        val candidate = buildCandidate(bytes)
        val file = writePackage(bytes)
        val factory = FakeSessionFactory()
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            UpdateSignatureVerifier { UpdateSignatureStatus.VERIFIED }
        )

        try {
            val result = VerifiedUpdatePackageInstaller(
                "com.example.app",
                coordinator,
                factory,
                persistState = { _, _, _ -> false }
            ).submit(candidate, file, emptyMap(), emptyMap())

            assertTrue(result is CoreResult.Rejected)
            assertFalse(factory.session.committed)
            assertTrue(factory.session.abandoned)
            assertEquals(
                com.evolute.core.update.UpdateState.REJECTED,
                coordinator.snapshot().state
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun failedPackageInstallerCommitMovesCoordinatorToRejected() {
        val bytes = "test apk bytes".toByteArray()
        val candidate = buildCandidate(bytes)
        val file = writePackage(bytes)
        val factory = FakeSessionFactory().apply { session.failCommit = true }
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            UpdateSignatureVerifier { UpdateSignatureStatus.VERIFIED }
        )

        try {
            val result = VerifiedUpdatePackageInstaller(
                "com.example.app",
                coordinator,
                factory,
                persistState = { _, _, _ -> true }
            ).submit(candidate, file, emptyMap(), emptyMap())

            assertTrue(result is CoreResult.Failure)
            assertEquals(com.evolute.core.update.UpdateState.REJECTED, coordinator.snapshot().state)
            assertEquals("UPDATE_INSTALL_HANDOFF_FAILED", coordinator.snapshot().reasonCode)
            assertTrue(factory.session.abandoned)
        } finally {
            file.delete()
        }
    }


}
