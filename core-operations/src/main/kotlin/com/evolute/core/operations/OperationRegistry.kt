package com.evolute.core.operations

import com.evolute.core.contracts.*
import java.time.Instant
import java.util.UUID

class OperationRegistry(
    private val clock: () -> Instant = Instant::now,
    private val repository: OperationRepository? = null
) {
    private val lock = Any()
    private val records = linkedMapOf<String, OperationRecord>()

    init {
        refreshFromRepository()
    }

    private fun refreshFromRepository() {
        repository?.loadOperations()?.forEach { record -> records[record.operationId] = record }
    }

    fun register(
        definition: OperationDefinition,
        initiatorId: String,
        coreInstanceId: String,
        inputDigest: String,
        correlationId: String? = null
    ): CoreResult<OperationRecord> = synchronized(lock) {
        if (definition.operationType.isBlank() ||
            definition.definitionVersion.isBlank() ||
            definition.ownerComponentId.isBlank() ||
            initiatorId.isBlank() || coreInstanceId.isBlank() || inputDigest.isBlank()
        ) {
            return@synchronized CoreResult.Rejected(
                CoreError(CoreErrorCode.VALIDATION_ERROR, "OPERATION_REGISTRATION_INVALID")
            )
        }
        val now = clock()
        val record = OperationRecord(
            operationId = UUID.randomUUID().toString(),
            operationType = definition.operationType,
            definitionVersion = definition.definitionVersion,
            initiatorId = initiatorId,
            coreInstanceId = coreInstanceId,
            inputDigest = inputDigest,
            correlationId = correlationId,
            state = OperationState.REGISTERED,
            stateVersion = 0,
            createdAtUtc = now,
            updatedAtUtc = now
        )
        try {
            repository?.saveOperation(record)
        } catch (_: Exception) {
            return@synchronized CoreResult.Rejected(
                CoreError(CoreErrorCode.INTEGRITY_ERROR, "OPERATION_PERSISTENCE_FAILED")
            )
        }
        records[record.operationId] = record
        CoreResult.Success(record)
    }

    /**
     * A process restart makes in-flight external work indeterminate. Never resume or
     * replay it automatically: persist UNKNOWN so a caller must reconcile first.
     */
    fun recoverInterruptedOperations(): List<OperationRecord> = synchronized(lock) {
        refreshFromRepository()
        records.values
            .filter { it.state in setOf(OperationState.PENDING, OperationState.RUNNING, OperationState.RECONCILING) }
            .sortedBy { it.createdAtUtc }
            .map { current ->
                val recovered = current.copy(
                    state = OperationState.UNKNOWN,
                    stateVersion = current.stateVersion + 1L,
                    updatedAtUtc = clock(),
                    resultCode = "PROCESS_RESTART_REQUIRES_RECONCILIATION"
                )
                repository?.saveOperation(recovered)
                records[recovered.operationId] = recovered
                recovered
            }
    }

    fun get(operationId: String): OperationRecord? = synchronized(lock) {
        refreshFromRepository()
        records[operationId]
    }

    fun transition(
        operationId: String,
        expectedVersion: Long,
        target: OperationState,
        resultCode: String? = null
    ): CoreResult<OperationRecord> = synchronized(lock) {
        // Refresh immediately before optimistic version checking. A registry instance
        // may outlive another Android process which has already advanced this record.
        try {
            refreshFromRepository()
        } catch (_: Exception) {
            return@synchronized CoreResult.Rejected(
                CoreError(CoreErrorCode.INTEGRITY_ERROR, "OPERATION_REPOSITORY_UNAVAILABLE")
            )
        }
        val current = records[operationId] ?: return@synchronized CoreResult.Rejected(
            CoreError(CoreErrorCode.VALIDATION_ERROR, "OPERATION_NOT_FOUND")
        )
        if (current.stateVersion != expectedVersion) {
            return@synchronized CoreResult.Rejected(
                CoreError(CoreErrorCode.CONFLICT, "OPERATION_VERSION_CONFLICT")
            )
        }
        if (target !in allowedTransitions.getValue(current.state)) {
            return@synchronized CoreResult.Rejected(
                CoreError(CoreErrorCode.CONFLICT, "OPERATION_TRANSITION_NOT_ALLOWED")
            )
        }
        val now = clock()
        val next = current.copy(
            state = target,
            stateVersion = current.stateVersion + 1,
            updatedAtUtc = now,
            startedAtUtc = if (target == OperationState.RUNNING) now else current.startedAtUtc,
            completedAtUtc = if (target in terminalStates) now else current.completedAtUtc,
            resultCode = resultCode
        )
        try {
            repository?.saveOperation(next)
        } catch (_: Exception) {
            // The durable repository performs the final compare-and-set inside its
            // transaction; translate cross-process races into a conflict, not a crash.
            refreshFromRepository()
            return@synchronized CoreResult.Rejected(
                CoreError(CoreErrorCode.CONFLICT, "OPERATION_VERSION_CONFLICT_OR_PERSISTENCE_FAILURE")
            )
        }
        records[operationId] = next
        CoreResult.Success(next)
    }

    private companion object {
        val terminalStates = setOf(
            OperationState.SUCCEEDED, OperationState.REJECTED,
            OperationState.FAILED, OperationState.CANCELLED
        )
        val allowedTransitions = mapOf(
            OperationState.REGISTERED to setOf(OperationState.VALIDATING, OperationState.REJECTED),
            OperationState.VALIDATING to setOf(OperationState.AUTHORIZED, OperationState.PENDING, OperationState.REJECTED, OperationState.FAILED),
            OperationState.AUTHORIZED to setOf(OperationState.PENDING, OperationState.REJECTED, OperationState.CANCELLED),
            OperationState.PENDING to setOf(OperationState.RUNNING, OperationState.CANCELLED, OperationState.UNKNOWN),
            OperationState.RUNNING to setOf(OperationState.SUCCEEDED, OperationState.FAILED, OperationState.UNKNOWN),
            OperationState.UNKNOWN to setOf(OperationState.RECONCILING),
            OperationState.RECONCILING to setOf(OperationState.SUCCEEDED, OperationState.FAILED, OperationState.PENDING, OperationState.UNKNOWN),
            OperationState.SUCCEEDED to emptySet(),
            OperationState.REJECTED to emptySet(),
            OperationState.FAILED to emptySet(),
            OperationState.CANCELLED to emptySet()
        )
    }
}
