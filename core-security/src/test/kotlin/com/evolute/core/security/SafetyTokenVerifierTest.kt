package com.evolute.core.security

import com.evolute.core.contracts.SafetyCheckRequest
import com.evolute.core.contracts.SafetyTokenClaims
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant

class SafetyTokenVerifierTest {
    private val now = Instant.parse("2026-12-09T12:00:00Z")
    private val request = SafetyCheckRequest(
        operationId = "op-1",
        operationType = "EXPORT",
        definitionVersion = "1.0",
        initiatorId = "user-1",
        coreInstanceId = "core-1",
        expectedStateVersion = 4,
        inputDigest = "sha256:input",
        requestedAtUtc = now
    )
    private val claims = SafetyTokenClaims(
        tokenId = "token-1",
        operationId = "op-1",
        operationType = "EXPORT",
        definitionVersion = "1.0",
        initiatorId = "user-1",
        coreInstanceId = "core-1",
        inputDigest = "sha256:input",
        policyVersion = "policy-7",
        stateVersion = 4,
        issuedAtUtc = now.minusSeconds(2),
        expiresAtUtc = now.plusSeconds(60),
        singleUse = true
    )

    private class ReplayStore : SafetyTokenReplayStore {
        val consumed = mutableSetOf<String>()
        override fun consumeOnce(tokenId: String, expiresAtUtc: Instant): Boolean =
            consumed.add(tokenId)
    }

    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

    private fun sign(pair: KeyPair, value: SafetyTokenClaims = claims): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(SafetyTokenVerifier.canonicalPayload(value))
            sign()
        }

    private fun verifier(pair: KeyPair?, store: ReplayStore = ReplayStore()) =
        SafetyTokenVerifier(pair?.public, store, { now }) to store

    @Test fun verifiesSignedContextAndConsumesSingleUseToken() {
        val pair = keyPair()
        val (verifier, store) = verifier(pair)
        val result = verifier.verify(claims, sign(pair), request, "policy-7")
        assertEquals(SafetyTokenVerificationStatus.VERIFIED, result.status)
        assertTrue("token-1" in store.consumed)
    }

    @Test fun rejectsTamperedClaimsAndSignature() {
        val pair = keyPair()
        val verifier = verifier(pair).first
        val changed = claims.copy(inputDigest = "sha256:other")
        val result = verifier.verify(changed, sign(pair), request, "policy-7")
        assertEquals("SAFETY_TOKEN_CONTEXT_MISMATCH", result.reasonCode)
        val badSignature = sign(pair).also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertEquals(
            "SAFETY_TOKEN_SIGNATURE_INVALID",
            verifier.verify(claims, badSignature, request, "policy-7").reasonCode
        )
    }

    @Test fun rejectsExpiredAndFutureIssuedTokens() {
        val pair = keyPair()
        val verifier = verifier(pair).first
        val expired = claims.copy(expiresAtUtc = now.minusSeconds(1))
        assertEquals(
            "SAFETY_TOKEN_EXPIRED_OR_NOT_YET_VALID",
            verifier.verify(expired, sign(pair, expired), request, "policy-7").reasonCode
        )
        val future = claims.copy(issuedAtUtc = now.plusSeconds(60))
        assertEquals(
            "SAFETY_TOKEN_EXPIRED_OR_NOT_YET_VALID",
            verifier.verify(future, sign(pair, future), request, "policy-7").reasonCode
        )
    }

    @Test fun rejectsReplayAndFailsClosedWithoutTrustedKey() {
        val pair = keyPair()
        val (verifier, store) = verifier(pair)
        val signature = sign(pair)
        assertEquals(SafetyTokenVerificationStatus.VERIFIED, verifier.verify(claims, signature, request, "policy-7").status)
        assertEquals("SAFETY_TOKEN_REPLAY_DETECTED", verifier.verify(claims, signature, request, "policy-7").reasonCode)
        assertFalse(store.consumed.isEmpty())

        val missing = SafetyTokenVerifier(null, store, { now })
        assertEquals(
            SafetyTokenVerificationStatus.UNAVAILABLE,
            missing.verify(claims, signature, request, "policy-7").status
        )
    }

    @Test fun rejectsPolicyAndStateVersionMismatch() {
        val pair = keyPair()
        val verifier = verifier(pair).first
        assertEquals(
            "SAFETY_TOKEN_CONTEXT_MISMATCH",
            verifier.verify(claims, sign(pair), request, "policy-8").reasonCode
        )
        val changedRequest = request.copy(expectedStateVersion = 5)
        assertEquals(
            "SAFETY_TOKEN_CONTEXT_MISMATCH",
            verifier.verify(claims, sign(pair), changedRequest, "policy-7").reasonCode
        )
    }
}
