package com.evolute.core.contracts

import java.time.Instant

enum class CoreResultStatus {
    SUCCESS, REJECTED, FAILED, PENDING, UNKNOWN
}

enum class CoreErrorCode {
    VALIDATION_ERROR,
    UNAVAILABLE,
    TIMEOUT,
    CONFLICT,
    PERMISSION_DENIED,
    INTEGRITY_ERROR,
    INTERNAL_ERROR
}

data class CoreError(
    val code: CoreErrorCode,
    val messageCode: String,
    val retryableAfterReconciliation: Boolean = false,
    /** Stable, privacy-safe technical cause for diagnostics; never contains credentials or payloads. */
    val diagnosticCode: String? = null
)

sealed interface CoreResult<out T> {
    data class Success<T>(val value: T) : CoreResult<T>
    data class Rejected(val error: CoreError) : CoreResult<Nothing>
    data class Failure(val error: CoreError) : CoreResult<Nothing>
    data class Pending(val operationId: String) : CoreResult<Nothing>
    data class Unknown(val operationId: String, val reasonCode: String) : CoreResult<Nothing>
}

data class ContractMetadata(
    val contractId: String,
    val contractVersion: String,
    val createdAtUtc: Instant,
    val requestId: String? = null,
    val correlationId: String? = null,
    val initiatorId: String? = null
)
