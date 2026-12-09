package com.evolute.core.security

import com.evolute.core.contracts.*
import java.time.Instant

fun interface IdentityProvider { fun currentIdentity(): IdentitySnapshot }
fun interface TrustEvaluator { fun evaluate(subjectId: String): TrustSnapshot }
fun interface PolicyEngine { fun evaluate(operationType: String, initiatorId: String): PolicyDecision }
fun interface AuditAvailabilityProvider { fun availability(): AuditAvailability }

class SafetyGate(
    private val identityProvider: IdentityProvider,
    private val trustEvaluator: TrustEvaluator,
    private val policyEngine: PolicyEngine,
    private val auditAvailabilityProvider: AuditAvailabilityProvider,
    private val clock: () -> Instant = Instant::now,
    private val safetyTokenVerifier: SafetyTokenVerifier? = null
) {
    fun evaluate(
        request: SafetyCheckRequest,
        definition: OperationDefinition,
        safetyToken: SafetyTokenEnvelope? = null
    ): SafetyCheckResult {
        val identity = identityProvider.currentIdentity()
        val trust = if (definition.requiresTrust) trustEvaluator.evaluate(request.initiatorId) else null
        val audit = if (definition.requiresAudit) auditAvailabilityProvider.availability()
            else AuditAvailability.AVAILABLE
        val policy = policyEngine.evaluate(request.operationType, request.initiatorId)
        val reasons = linkedSetOf<String>()

        if (identity.subjectId != request.initiatorId || identity.status != IdentityStatus.VERIFIED) {
            reasons += "IDENTITY_NOT_VERIFIED"
        }
        if (definition.requiresTrust && trust?.status != TrustStatus.TRUSTED) {
            reasons += "TRUST_NOT_CONFIRMED"
        }
        if (policy.effect != PolicyEffect.ALLOW) reasons += policy.reasonCode
        if (definition.requiresAudit && audit != AuditAvailability.AVAILABLE) {
            reasons += "AUDIT_UNAVAILABLE"
        }

        var tokenUnavailable = false
        if (definition.safetyClass == SafetyClass.PROTECTED) {
            if (safetyToken == null) {
                reasons += "SAFETY_TOKEN_MISSING"
            } else if (safetyTokenVerifier == null) {
                reasons += "SAFETY_TOKEN_VERIFIER_UNAVAILABLE"
                tokenUnavailable = true
            } else if (reasons.isEmpty()) {
                // Do not consume a single-use token when another prerequisite already denies the operation.
                val verification = safetyTokenVerifier.verify(
                    safetyToken.claims,
                    safetyToken.signatureBytes,
                    request,
                    policy.policyVersion
                )
                when (verification.status) {
                    SafetyTokenVerificationStatus.VERIFIED -> Unit
                    SafetyTokenVerificationStatus.REJECTED -> reasons += verification.reasonCode
                    SafetyTokenVerificationStatus.UNAVAILABLE -> {
                        reasons += verification.reasonCode
                        tokenUnavailable = true
                    }
                }
            }
        }

        val indeterminate = tokenUnavailable ||
            identity.status == IdentityStatus.UNKNOWN ||
            (definition.requiresTrust && trust?.status == TrustStatus.UNKNOWN) ||
            (definition.requiresAudit && audit == AuditAvailability.UNKNOWN)
        val decision = when {
            indeterminate -> SafetyDecision.INDETERMINATE
            reasons.isNotEmpty() -> SafetyDecision.DENY
            else -> SafetyDecision.ALLOW
        }
        return SafetyCheckResult(
            request.operationId,
            decision,
            reasons,
            clock(),
            policy.policyVersion,
            trust?.status,
            identity.status,
            audit
        )
    }
}
