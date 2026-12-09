package com.evolute.telemetrypro.data

import android.content.Context
import java.io.ByteArrayInputStream
import java.security.PublicKey
import java.security.cert.CertificateFactory

/**
 * Loads a release-controlled X.509 signer certificate bundled as a raw resource.
 * The resource is public verification material, never a private signing key.
 * Missing or invalid material returns null so all cryptographic gates remain closed.
 */
object PinnedSignerKeyLoader {
    fun loadCertificatePublicKey(context: Context, resourceName: String): PublicKey? =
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
            CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(encoded))
                .publicKey
        }.getOrNull()
}
