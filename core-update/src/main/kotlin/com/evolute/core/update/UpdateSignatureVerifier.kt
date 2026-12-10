package com.evolute.core.update

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.PublicKey
import java.security.Signature

enum class UpdateSignatureStatus { VERIFIED, INVALID, UNAVAILABLE }

fun interface UpdateSignatureVerifier {
    fun verify(candidate: UpdateCandidate): UpdateSignatureStatus
}

/** Verifies detached release signatures against a separately provisioned trusted signer key. */
class JcaUpdateSignatureVerifier(
    private val trustedSigner: PublicKey?
) : UpdateSignatureVerifier {
    val signerKeyAvailable: Boolean get() = trustedSigner != null

    override fun verify(candidate: UpdateCandidate): UpdateSignatureStatus {
        val key = trustedSigner ?: return UpdateSignatureStatus.UNAVAILABLE
        if (candidate.signature.isEmpty()) return UpdateSignatureStatus.INVALID
        return try {
            val algorithm = when (key.algorithm.uppercase()) {
                "EC", "ECDSA" -> "SHA256withECDSA"
                "RSA" -> "SHA256withRSA"
                else -> return UpdateSignatureStatus.INVALID
            }
            val verifier = Signature.getInstance(algorithm)
            verifier.initVerify(key)
            verifier.update(canonicalPayload(candidate))
            if (verifier.verify(candidate.signature)) UpdateSignatureStatus.VERIFIED
            else UpdateSignatureStatus.INVALID
        } catch (_: Exception) {
            UpdateSignatureStatus.INVALID
        }
    }

    companion object {
        /** The detached signature covers version, package digest and all compatibility requirements. */
        fun canonicalPayload(candidate: UpdateCandidate): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeString("EVOLUTE_TELEMETRY_PRO_UPDATE_V1")
                out.writeString(candidate.version)
                out.writeString(candidate.packageDigest.lowercase())
                val requirements = candidate.requirements.sortedBy { it.componentId }
                out.writeInt(requirements.size)
                requirements.forEach { requirement ->
                    out.writeString(requirement.componentId)
                    out.writeString(requirement.minimumVersion)
                    out.writeString(requirement.maximumExclusiveVersion ?: "")
                    val contracts = requirement.requiredContractVersions.toSortedMap()
                    out.writeInt(contracts.size)
                    contracts.forEach { (id, version) ->
                        out.writeString(id)
                        out.writeString(version)
                    }
                }
            }
            return bytes.toByteArray()
        }

        private fun DataOutputStream.writeString(value: String) {
            val encoded = value.toByteArray(Charsets.UTF_8)
            writeInt(encoded.size)
            write(encoded)
        }
    }
}
