package com.evolute.core.update

import com.evolute.core.compatibility.CompatibilityChecker
import com.evolute.core.contracts.*
import java.time.Instant
import java.io.InputStream

enum class UpdateState {
    IDLE, RECEIVED, SIGNATURE_VERIFIED, COMPATIBILITY_CHECKED, READY_TO_APPLY,
    APPLYING, APPLIED, REJECTED, UNKNOWN, RECONCILING
}

data class UpdateCandidate(
    val version: String,
    /** SHA-256 of the exact package bytes consumed by the download adapter. */
    val packageDigest: String,
    /** Detached SHA256withECDSA or SHA256withRSA signature over the canonical update manifest. */
    val signature: ByteArray,
    val requirements: List<CompatibilityRequirement>
) {
    companion object {
        /**
         * Build a candidate from the exact downloaded package stream. The stream is
         * consumed. This binds the manifest to the bytes read here, but does not make
         * the source file immutable or prove that later installer bytes are identical;
         * the installer handoff must re-hash the exact staged bytes before commit.
         */
        fun fromDownloadedPackage(
            version: String,
            packageStream: InputStream,
            signature: ByteArray,
            requirements: List<CompatibilityRequirement>
        ): UpdateCandidate = UpdateCandidate(
            version = version,
            packageDigest = UpdatePackageDigest.sha256(packageStream),
            signature = signature.copyOf(),
            requirements = requirements.toList()
        )
    }
}

data class UpdateSnapshot(
    val state: UpdateState,
    val candidateVersion: String?,
    val reasonCode: String?,
    val changedAtUtc: Instant
)

class UpdateCoordinator(
    private val compatibility: CompatibilityChecker,
    private val signatureVerifier: UpdateSignatureVerifier? = null,
    private val clock: () -> Instant = Instant::now
) {
    private var current = UpdateSnapshot(UpdateState.IDLE, null, null, clock())

    @Synchronized fun snapshot() = current

    @Synchronized
    fun inspect(
        candidate: UpdateCandidate,
        componentVersions: Map<String, String>,
        contractVersions: Map<String, String>
    ): UpdateSnapshot {
        if (candidate.version.isBlank() ||
            !candidate.packageDigest.matches(Regex("^[a-fA-F0-9]{64}$"))
        ) return set(UpdateState.REJECTED, candidate.version, "UPDATE_METADATA_INVALID")

        val verifier = signatureVerifier
            ?: return set(UpdateState.REJECTED, candidate.version, "UPDATE_SIGNER_KEY_UNAVAILABLE")
        when (verifier.verify(candidate)) {
            UpdateSignatureStatus.UNAVAILABLE ->
                return set(UpdateState.REJECTED, candidate.version, "UPDATE_SIGNER_KEY_UNAVAILABLE")
            UpdateSignatureStatus.INVALID ->
                return set(UpdateState.REJECTED, candidate.version, "UPDATE_SIGNATURE_INVALID")
            UpdateSignatureStatus.VERIFIED -> Unit
        }

        set(UpdateState.SIGNATURE_VERIFIED, candidate.version, null)
        val report = compatibility.check(candidate.requirements, componentVersions, contractVersions)
        if (!report.compatible) return set(UpdateState.REJECTED, candidate.version, "UPDATE_INCOMPATIBLE")
        set(UpdateState.COMPATIBILITY_CHECKED, candidate.version, null)
        return set(UpdateState.READY_TO_APPLY, candidate.version, null)
    }

    private fun set(state: UpdateState, version: String?, reason: String?) =
        UpdateSnapshot(state, version, reason, clock()).also { current = it }
}
