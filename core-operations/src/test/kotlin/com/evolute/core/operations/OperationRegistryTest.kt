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
}
