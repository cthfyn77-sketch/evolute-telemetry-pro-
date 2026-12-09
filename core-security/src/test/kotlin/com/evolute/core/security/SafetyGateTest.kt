package com.evolute.core.security
import com.evolute.core.contracts.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class SafetyGateTest {
 private val now=Instant.parse("2026-12-09T00:00:00Z")
 private val definition=OperationDefinition("EXPORT","1.0.0","core-data",requiresTrust=true,requiresAudit=true,idempotencyPolicy=IdempotencyPolicy.STRICT_SINGLE_EXECUTION,safetyClass=SafetyClass.PROTECTED)
 @Test fun deniesWhenAuditUnavailable() {
  val gate=SafetyGate(IdentityProvider{IdentitySnapshot("user",IdentityStatus.VERIFIED,now,1)},TrustEvaluator{TrustSnapshot(it,TrustStatus.TRUSTED,now,1)},PolicyEngine{_,_->PolicyDecision(PolicyEffect.ALLOW,"1","ALLOWED")},AuditAvailabilityProvider{AuditAvailability.UNAVAILABLE},{now})
  assertEquals(SafetyDecision.DENY,gate.evaluate(SafetyCheckRequest("op","EXPORT","1.0.0","user","core",1,"digest",now),definition).decision)
 }
 @Test fun unknownIdentityIsIndeterminate() {
  val gate=SafetyGate(IdentityProvider{IdentitySnapshot("user",IdentityStatus.UNKNOWN,now,1)},TrustEvaluator{TrustSnapshot(it,TrustStatus.TRUSTED,now,1)},PolicyEngine{_,_->PolicyDecision(PolicyEffect.ALLOW,"1","ALLOWED")},AuditAvailabilityProvider{AuditAvailability.AVAILABLE},{now})
  assertEquals(SafetyDecision.INDETERMINATE,gate.evaluate(SafetyCheckRequest("op","EXPORT","1.0.0","user","core",1,"digest",now),definition).decision)
 }
}
