package com.evolute.core.security
import com.evolute.core.contracts.*
import java.time.Instant

fun interface IdentityProvider { fun currentIdentity(): IdentitySnapshot }
fun interface TrustEvaluator { fun evaluate(subjectId:String): TrustSnapshot }
fun interface PolicyEngine { fun evaluate(operationType:String,initiatorId:String): PolicyDecision }
fun interface AuditAvailabilityProvider { fun availability(): AuditAvailability }

class SafetyGate(
 private val identityProvider:IdentityProvider,
 private val trustEvaluator:TrustEvaluator,
 private val policyEngine:PolicyEngine,
 private val auditAvailabilityProvider:AuditAvailabilityProvider,
 private val clock:()->Instant=Instant::now
) {
 fun evaluate(request:SafetyCheckRequest,definition:OperationDefinition):SafetyCheckResult {
  val identity=identityProvider.currentIdentity()
  val trust=if(definition.requiresTrust) trustEvaluator.evaluate(request.initiatorId) else null
  val audit=if(definition.requiresAudit) auditAvailabilityProvider.availability() else AuditAvailability.AVAILABLE
  val policy=policyEngine.evaluate(request.operationType,request.initiatorId)
  val reasons=linkedSetOf<String>()
  if(identity.subjectId!=request.initiatorId || identity.status!=IdentityStatus.VERIFIED) reasons += "IDENTITY_NOT_VERIFIED"
  if(definition.requiresTrust && trust?.status!=TrustStatus.TRUSTED) reasons += "TRUST_NOT_CONFIRMED"
  if(policy.effect!=PolicyEffect.ALLOW) reasons += policy.reasonCode
  if(definition.requiresAudit && audit!=AuditAvailability.AVAILABLE) reasons += "AUDIT_UNAVAILABLE"
  val indeterminate=identity.status==IdentityStatus.UNKNOWN ||
   (definition.requiresTrust && trust?.status==TrustStatus.UNKNOWN) ||
   (definition.requiresAudit && audit==AuditAvailability.UNKNOWN)
  val decision=when { indeterminate->SafetyDecision.INDETERMINATE; reasons.isNotEmpty()->SafetyDecision.DENY; else->SafetyDecision.ALLOW }
  return SafetyCheckResult(request.operationId,decision,reasons,clock(),policy.policyVersion,trust?.status,identity.status,audit)
 }
}
