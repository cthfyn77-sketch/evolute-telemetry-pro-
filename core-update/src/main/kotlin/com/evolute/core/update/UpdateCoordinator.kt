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

    @Synchronized
    fun markApplying(version: String): UpdateSnapshot {
        if (current.state != UpdateState.READY_TO_APPLY || current.candidateVersion != version) {
            return set(UpdateState.REJECTED, version, "UPDATE_STATE_CONFLICT")
        }
        return set(UpdateState.APPLYING, version, null)
    }

    /**
     * Reconstruct the in-flight state when Android delivers a PackageInstaller
     * callback after the application process has been recreated.
     */
    @Synchronized
    fun restoreApplying(version: String): UpdateSnapshot {
        if (version.isBlank()) return set(UpdateState.UNKNOWN, null, "UPDATE_RESULT_VERSION_MISSING")
        return when {
            current.state == UpdateState.IDLE || current.state == UpdateState.UNKNOWN ->
                set(UpdateState.APPLYING, version, null)
            current.state == UpdateState.APPLYING && current.candidateVersion == version ->
                current
            else -> set(UpdateState.UNKNOWN, version, "UPDATE_RESULT_STATE_MISMATCH")
        }
    }

    @Synchronized
    fun completeInstallation(version: String, applied: Boolean, reasonCode: String? = null): UpdateSnapshot {
        if (current.state != UpdateState.APPLYING || current.candidateVersion != version) {
            return set(UpdateState.UNKNOWN, version, "UPDATE_RESULT_STATE_MISMATCH")
        }
        return if (applied) {
            set(UpdateState.APPLIED, version, null)
        } else {
            set(UpdateState.REJECTED, version, reasonCode ?: "UPDATE_INSTALL_FAILED")
        }
    }

    private fun set(state: UpdateState, version: String?, reason: String?) =
        UpdateSnapshot(state, version, reason, clock()).also { current = it }
}
