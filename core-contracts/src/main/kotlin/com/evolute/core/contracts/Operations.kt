package com.evolute.core.contracts

import java.time.Instant

enum class OperationState {
    REGISTERED, VALIDATING, AUTHORIZED, PENDING, RUNNING,
    SUCCEEDED, REJECTED, FAILED, CANCELLED, UNKNOWN, RECONCILING
}

enum class IdempotencyPolicy {
    STRICT_SINGLE_EXECUTION,
    SAFE_RETRY_AFTER_RECONCILIATION,
    NATURALLY_IDEMPOTENT,
    NON_RETRYABLE
}

enum class SafetyClass {
    STANDARD, PROTECTED
}

data class OperationDefinition(
    val operationType: String,
    val definitionVersion: String,
    val ownerComponentId: String,
    val requiredCapabilities: Set<String> = emptySet(),
    val requiredPermissions: Set<String> = emptySet(),
    val requiresTrust: Boolean = false,
    val requiresAudit: Boolean = false,
    val idempotencyPolicy: IdempotencyPolicy,
    val safetyClass: SafetyClass
)

data class OperationRecord(
    val operationId: String,
    val operationType: String,
    val definitionVersion: String,
    val initiatorId: String,
    val coreInstanceId: String,
    val inputDigest: String,
    val correlationId: String?,
    val state: OperationState,
    val stateVersion: Long,
    val createdAtUtc: Instant,
    val updatedAtUtc: Instant,
    val startedAtUtc: Instant? = null,
    val completedAtUtc: Instant? = null,
    val resultCode: String? = null,
    val restrictions: Set<String> = emptySet()
)

/** Immutable durable history entry for one accepted operation state transition. */
data class OperationTransitionRecord(
    val operationId: String,
    val stateVersion: Long,
    val state: OperationState,
    val changedAtUtc: Instant,
    val resultCode: String? = null,
    val restrictions: Set<String> = emptySet()
)
