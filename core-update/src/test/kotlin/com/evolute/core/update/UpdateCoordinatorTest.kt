package com.evolute.core.update

import com.evolute.core.compatibility.CompatibilityChecker
import com.evolute.core.contracts.CompatibilityRequirement
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.io.ByteArrayInputStream

class UpdateCoordinatorTest {
    private val digest = "a".repeat(64)

    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

    private fun candidate(signature: ByteArray = byteArrayOf(1)) = UpdateCandidate(
        version = "1.0",
        packageDigest = digest,
        signature = signature,
        requirements = listOf(CompatibilityRequirement("core", "1.0"))
    )

    private fun sign(pair: KeyPair, candidate: UpdateCandidate): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(JcaUpdateSignatureVerifier.canonicalPayload(candidate))
            sign()
        }

    @Test fun rejectsWhenTrustedSignerKeyIsNotProvisioned() {
        val coordinator = UpdateCoordinator(CompatibilityChecker())
        val result = coordinator.inspect(candidate(), emptyMap(), emptyMap())
        assertEquals(UpdateState.REJECTED, result.state)
        assertEquals("UPDATE_SIGNER_KEY_UNAVAILABLE", result.reasonCode)
    }

    @Test fun rejectsInvalidSignature() {
        val pair = keyPair()
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            JcaUpdateSignatureVerifier(pair.public)
        )
        val result = coordinator.inspect(candidate(), emptyMap(), emptyMap())
        assertEquals(UpdateState.REJECTED, result.state)
        assertEquals("UPDATE_SIGNATURE_INVALID", result.reasonCode)
    }

    @Test fun acceptsOnlyCryptographicallySignedCompatibleCandidate() {
        val pair = keyPair()
        val unsigned = candidate()
        val signed = unsigned.copy(signature = sign(pair, unsigned))
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            JcaUpdateSignatureVerifier(pair.public)
        )
        val result = coordinator.inspect(signed, mapOf("core" to "1.0"), emptyMap())
        assertEquals(UpdateState.READY_TO_APPLY, result.state)
        assertEquals(null, result.reasonCode)
    }

    @Test fun rejectsManifestTamperingEvenWhenPackageDigestIsUnchanged() {
        val pair = keyPair()
        val unsigned = candidate()
        val signed = unsigned.copy(signature = sign(pair, unsigned))
        val tampered = signed.copy(
            requirements = listOf(CompatibilityRequirement("core", "0.1"))
        )
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            JcaUpdateSignatureVerifier(pair.public)
        )
        val result = coordinator.inspect(tampered, mapOf("core" to "1.0"), emptyMap())
        assertEquals(UpdateState.REJECTED, result.state)
        assertEquals("UPDATE_SIGNATURE_INVALID", result.reasonCode)
    }

    @Test fun rejectsMalformedPackageDigest() {
        val pair = keyPair()
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            JcaUpdateSignatureVerifier(pair.public)
        )
        val result = coordinator.inspect(candidate().copy(packageDigest = "digest"), emptyMap(), emptyMap())
        assertEquals("UPDATE_METADATA_INVALID", result.reasonCode)
    }

    @Test fun downloadedPackageFactoryBindsCandidateToExactStreamBytes() {
        val packageBytes = "package-bytes".toByteArray()
        val candidate = UpdateCandidate.fromDownloadedPackage(
            version = "1.0",
            packageStream = ByteArrayInputStream(packageBytes),
            signature = byteArrayOf(1, 2, 3),
            requirements = listOf(CompatibilityRequirement("core", "1.0"))
        )
        assertEquals(
            "9d7ec3059a3be4a437e8028d9a498f2fd4adfa7183af52ecc712704ee1dc8260",
            candidate.packageDigest
        )
    }

    @Test fun computesSha256FromExactPackageBytes() {
        val digest = UpdatePackageDigest.sha256(ByteArrayInputStream("package-bytes".toByteArray()))
        assertEquals(
            "9d7ec3059a3be4a437e8028d9a498f2fd4adfa7183af52ecc712704ee1dc8260",
            digest
        )
    }

    @Test fun rejectsSignatureFromUntrustedSigner() {
        val trusted = keyPair()
        val other = keyPair()
        val unsigned = candidate()
        val wrongSignature = unsigned.copy(signature = sign(other, unsigned))
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            JcaUpdateSignatureVerifier(trusted.public)
        )
        val result = coordinator.inspect(wrongSignature, emptyMap(), emptyMap())
        assertEquals("UPDATE_SIGNATURE_INVALID", result.reasonCode)
    }


    @Test
    fun acceptsRsaSignatureWhenPinnedReleaseCertificateUsesRsa() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val unsigned = candidate()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(JcaUpdateSignatureVerifier.canonicalPayload(unsigned))
            sign()
        }
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            JcaUpdateSignatureVerifier(pair.public)
        )

        val result = coordinator.inspect(
            unsigned.copy(signature = signature),
            mapOf("core" to "1.0"),
            emptyMap()
        )

        assertEquals(UpdateState.READY_TO_APPLY, result.state)
    }



    @Test
    fun updateStateMovesFromReadyThroughApplyingToApplied() {
        val pair = keyPair()
        val unsigned = candidate()
        val signed = unsigned.copy(signature = sign(pair, unsigned))
        val coordinator = UpdateCoordinator(
            CompatibilityChecker(),
            JcaUpdateSignatureVerifier(pair.public)
        )
        assertEquals(
            UpdateState.READY_TO_APPLY,
            coordinator.inspect(signed, mapOf("core" to "1.0"), emptyMap()).state
        )

        assertEquals(UpdateState.APPLYING, coordinator.markApplying(signed.version).state)
        assertEquals(
            UpdateState.APPLIED,
            coordinator.completeInstallation(signed.version, applied = true).state
        )
    }

    @Test
    fun updateStateRejectsStaleOrOutOfOrderInstallResult() {
        val coordinator = UpdateCoordinator(CompatibilityChecker())
        val result = coordinator.completeInstallation("1.0", applied = true)
        assertEquals(UpdateState.UNKNOWN, result.state)
        assertEquals("UPDATE_RESULT_STATE_MISMATCH", result.reasonCode)
    }



    @Test
    fun restoresApplyingStateBeforeReceivingPostRestartInstallResult() {
        val coordinator = UpdateCoordinator(CompatibilityChecker())
        assertEquals(UpdateState.APPLYING, coordinator.restoreApplying("1.0").state)
        assertEquals(
            UpdateState.APPLIED,
            coordinator.completeInstallation("1.0", applied = true).state
        )
    }


}
