package com.evolute.core.contracts
import java.time.Instant

enum class IdentityStatus { VERIFIED, UNVERIFIED, EXPIRED, LOCKED, UNKNOWN }
enum class TrustStatus { TRUSTED, UNTRUSTED, EXPIRED, UNKNOWN }
enum class PolicyEffect { ALLOW, DENY }
enum class SafetyDecision { ALLOW, DENY, INDETERMINATE }
enum class AuditAvailability { AVAILABLE, UNAVAILABLE, UNKNOWN }

data class IdentitySnapshot(val subjectId:String,val status:IdentityStatus,val checkedAtUtc:Instant,val identityVersion:Long)
data class TrustSnapshot(val subjectId:String,val status:TrustStatus,val checkedAtUtc:Instant,val trustVersion:Long,val reasonCode:String?=null)
data class PolicyDecision(val effect:PolicyEffect,val policyVersion:String,val reasonCode:String)
data class SafetyCheckRequest(val operationId:String,val operationType:String,val definitionVersion:String,val initiatorId:String,val coreInstanceId:String,val expectedStateVersion:Long,val inputDigest:String,val requestedAtUtc:Instant)
data class SafetyCheckResult(val operationId:String,val decision:SafetyDecision,val reasonCodes:Set<String>,val checkedAtUtc:Instant,val policyVersion:String?,val trustStatus:TrustStatus?,val identityStatus:IdentityStatus?,val auditAvailability:AuditAvailability)
data class SafetyTokenClaims(val tokenId:String,val operationId:String,val operationType:String,val definitionVersion:String,val initiatorId:String,val coreInstanceId:String,val inputDigest:String,val policyVersion:String,val stateVersion:Long,val issuedAtUtc:Instant,val expiresAtUtc:Instant,val singleUse:Boolean)
data class ConfigurationSnapshot(val configurationId:String,val schemaVersion:String,val version:Long,val values:Map<String,String>,val digest:String,val createdAtUtc:Instant,val updatedAtUtc:Instant)
data class CompatibilityRequirement(val componentId:String,val minimumVersion:String,val maximumExclusiveVersion:String?=null,val requiredContractVersions:Map<String,String> = emptyMap())
data class CompatibilityReport(val compatible:Boolean,val checkedAtUtc:Instant,val violations:List<String>,val componentVersions:Map<String,String>)
