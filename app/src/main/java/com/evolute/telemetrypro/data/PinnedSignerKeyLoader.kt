package com.evolute.telemetrypro.data

import android.content.Context
import java.io.ByteArrayInputStream
import java.security.PublicKey
import java.security.MessageDigest
import java.security.cert.CertificateFactory

/**
 * Loads a release-controlled X.509 signer certificate bundled as a raw resource.
 * The resource is public verification material, never a private signing key.
 * Missing or invalid material returns null so all cryptographic gates remain closed.
 */
object PinnedSignerKeyLoader {
    const val PERMANENT_UPDATE_SIGNER_SHA256 =
        "ee10dbf808f3362a5bc1a987a9c6c155a770c21e7bfcc53e2f482225c7ba8bcf"

    fun loadCertificatePublicKey(
        context: Context,
        resourceName: String,
        expectedSha256Fingerprint: String? = null
    ): PublicKey? =
        runCatching {
            require(resourceName.matches(Regex("^[a-z][a-z0-9_]*$")))
            val resourceId = context.applicationContext.resources.getIdentifier(
                resourceName,
                "raw",
                context.applicationContext.packageName
            )
            require(resourceId != 0) { "TRUSTED_SIGNER_CERTIFICATE_NOT_FOUND" }
            val encoded = context.applicationContext.resources.openRawResource(resourceId).use { it.readBytes() }
            require(encoded.isNotEmpty()) { "TRUSTED_SIGNER_CERTIFICATE_EMPTY" }
            if (expectedSha256Fingerprint != null) {
                require(expectedSha256Fingerprint.matches(Regex("^[a-fA-F0-9]{64}$")))
                val actual = MessageDigest.getInstance("SHA-256").digest(encoded)
                    .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
                require(actual.equals(expectedSha256Fingerprint, ignoreCase = true)) {
                    "TRUSTED_SIGNER_CERTIFICATE_FINGERPRINT_MISMATCH"
                }
            }
            CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(encoded))
                .publicKey
        }.getOrNull()
}
