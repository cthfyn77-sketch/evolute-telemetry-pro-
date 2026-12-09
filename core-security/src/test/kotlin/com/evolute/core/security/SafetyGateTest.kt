package com.evolute.core.security

import com.evolute.core.contracts.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant

class SafetyGateTest {
    private val now = Instant.parse("2026-12-09T00:00:00Z")
    private val definition = OperationDefinition(
        "EXPORT", "1.0.0", "core-data",
        requiresTrust = true,
        requiresAudit = true,
        idempotencyPolicy = IdempotencyPolicy.STRICT_SINGLE_EXECUTION,
        safetyClass = SafetyClass.PROTECTED
    )
    private val request = SafetyCheckRequest(
        "op", "EXPORT", "1.0.0", "user", "core", 1, "digest", now
    )

    private fun gate(
        tokenVerifier: SafetyTokenVerifier? = null,
        identityStatus: IdentityStatus = IdentityStatus.VERIFIED,
        audit: AuditAvailability = AuditAvailability.AVAILABLE
    ) = SafetyGate(
        IdentityProvider { IdentitySnapshot("user", identityStatus, now, 1) },
        TrustEvaluator { TrustSnapshot(it, TrustStatus.TRUSTED, now, 1) },
        PolicyEngine { _, _ -> PolicyDecision(PolicyEffect.ALLOW, "policy-1", "ALLOWED") },
        AuditAvailabilityProvider { audit },
        { now },
        tokenVerifier
    )

    @Test fun deniesWhenAuditUnavailable() {
        val result = gate(audit = AuditAvailability.UNAVAILABLE).evaluate(request, definition)
        assertEquals(SafetyDecision.DENY, result.decision)
        assertEquals(true, "AUDIT_UNAVAILABLE" in result.reasonCodes)
    }

    @Test fun unknownIdentityIsIndeterminate() {
        val result = gate(identityStatus = IdentityStatus.UNKNOWN).evaluate(request, definition)
        assertEquals(SafetyDecision.INDETERMINATE, result.decision)
    }

    @Test fun protectedOperationRequiresCryptographicallyVerifiedToken() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val claims = SafetyTokenClaims(
            "token-1", "op", "EXPORT", "1.0.0", "user", "core", "digest",
            "policy-1", 1, now.minusSeconds(1), now.plusSeconds(60), true
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(SafetyTokenVerifier.canonicalPayload(claims))
            sign()
        }
        val replay = mutableSetOf<String>()
        val verifier = SafetyTokenVerifier(
            pair.public,
            SafetyTokenReplayStore { tokenId, _ -> replay.add(tokenId) },
            { now }
        )
        val result = gate(tokenVerifier = verifier).evaluate(
            request, definition, SafetyTokenEnvelope(claims, signature)
        )
        assertEquals(SafetyDecision.ALLOW, result.decision)
    }

    @Test fun rejectsMissingOrInvalidSafetyToken() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val claims = SafetyTokenClaims(
            "token-2", "op", "EXPORT", "1.0.0", "user", "core", "digest",
            "policy-1", 1, now.minusSeconds(1), now.plusSeconds(60), true
        )
        val verifier = SafetyTokenVerifier(
            pair.public,
            SafetyTokenReplayStore { _, _ -> true },
            { now }
        )
        val missing = gate(tokenVerifier = verifier).evaluate(request, definition)
        assertEquals(SafetyDecision.DENY, missing.decision)
        val invalid = gate(tokenVerifier = verifier).evaluate(
            request, definition, SafetyTokenEnvelope(claims, byteArrayOf(1, 2, 3))
        )
        assertEquals(SafetyDecision.DENY, invalid.decision)
    }

    @Test fun doesNotConsumeSingleUseTokenWhenAuditAlreadyDeniesOperation() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val claims = SafetyTokenClaims(
            "token-audit", "op", "EXPORT", "1.0.0", "user", "core", "digest",
            "policy-1", 1, now.minusSeconds(1), now.plusSeconds(60), true
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(SafetyTokenVerifier.canonicalPayload(claims))
            sign()
        }
        val replay = mutableSetOf<String>()
        val verifier = SafetyTokenVerifier(
            pair.public,
            SafetyTokenReplayStore { tokenId, _ -> replay.add(tokenId) },
            { now }
        )
        val result = gate(tokenVerifier = verifier, audit = AuditAvailability.UNAVAILABLE)
            .evaluate(request, definition, SafetyTokenEnvelope(claims, signature))
        assertEquals(SafetyDecision.DENY, result.decision)
        assertEquals(emptySet<String>(), replay)
    }

}
