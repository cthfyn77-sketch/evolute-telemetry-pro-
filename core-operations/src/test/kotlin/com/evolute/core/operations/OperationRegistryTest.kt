package com.evolute.core.operations

import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test

class OperationRegistryTest {
    private val definition = OperationDefinition(
        operationType = "ANALYSIS",
        definitionVersion = "1.0.0",
        ownerComponentId = "core-analytics",
        idempotencyPolicy = IdempotencyPolicy.NATURALLY_IDEMPOTENT,
        safetyClass = SafetyClass.STANDARD
    )

    @Test
    fun operationMustBeRegisteredAndTransitionsAreVersioned() {
        val registry = OperationRegistry()
        val registered = registry.register(definition, "user", "core", "digest")
        assertTrue(registered is CoreResult.Success)
        val record = (registered as CoreResult.Success).value
        val validating = registry.transition(record.operationId, 0, OperationState.VALIDATING)
        assertTrue(validating is CoreResult.Success)
        assertEquals(1L, (validating as CoreResult.Success).value.stateVersion)
    }

    @Test
    fun unknownRequiresReconciliationBeforeCompletion() {
        val registry = OperationRegistry()
        val record = (registry.register(definition, "user", "core", "digest") as CoreResult.Success).value
        registry.transition(record.operationId, 0, OperationState.VALIDATING)
        registry.transition(record.operationId, 1, OperationState.AUTHORIZED)
        registry.transition(record.operationId, 2, OperationState.PENDING)
        registry.transition(record.operationId, 3, OperationState.UNKNOWN)
        val forbidden = registry.transition(record.operationId, 4, OperationState.RUNNING)
        assertTrue(forbidden is CoreResult.Rejected)
        val reconcile = registry.transition(record.operationId, 4, OperationState.RECONCILING)
        assertTrue(reconcile is CoreResult.Success)
    }

    @Test
    fun independentRegistryInstancesRefreshAndRejectStaleVersions() {
        val sharedRepository = SharedOperationRepository()
        val firstProcess = OperationRegistry(repository = sharedRepository)
        val secondProcess = OperationRegistry(repository = sharedRepository)

        val registered = firstProcess.register(definition, "user", "core-a", "digest")
        assertTrue(registered is CoreResult.Success)
        val record = (registered as CoreResult.Success).value

        // The second registry was created before registration and must still see it.
        val validating = secondProcess.transition(record.operationId, 0, OperationState.VALIDATING)
        assertTrue(validating is CoreResult.Success)
        assertEquals(OperationState.VALIDATING, firstProcess.get(record.operationId)?.state)

        // The first registry's cached version is now stale; it must not overwrite
        // the transition committed by the other process.
        val staleWrite = firstProcess.transition(record.operationId, 0, OperationState.REJECTED)
        assertTrue(staleWrite is CoreResult.Rejected)
        assertEquals(OperationState.VALIDATING, firstProcess.get(record.operationId)?.state)
    }

    private class SharedOperationRepository : OperationRepository {
        private val records = linkedMapOf<String, OperationRecord>()

        @Synchronized
        override fun loadOperations(): List<OperationRecord> = records.values.toList()

        @Synchronized
        override fun saveOperation(record: OperationRecord) {
            val current = records[record.operationId]
            if (current == null && record.stateVersion != 0L) {
                throw IllegalStateException("OPERATION_INITIAL_VERSION_INVALID")
            }
            if (current != null && record.stateVersion != current.stateVersion + 1L) {
                throw IllegalStateException("OPERATION_VERSION_CONFLICT")
            }
            records[record.operationId] = record
        }

        override fun loadOperationTransitions(operationId: String): List<OperationTransitionRecord> =
            emptyList()
    }
}
