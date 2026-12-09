package com.evolute.core.operations

import com.evolute.core.contracts.OperationRecord

/** Durable store for versioned operation state. */
interface OperationRepository {
    fun loadOperations(): List<OperationRecord>
    fun saveOperation(record: OperationRecord)
    fun loadOperationTransitions(operationId: String): List<com.evolute.core.contracts.OperationTransitionRecord>
}
