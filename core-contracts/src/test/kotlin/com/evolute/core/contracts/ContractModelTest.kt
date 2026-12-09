package com.evolute.core.contracts

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class ContractModelTest {
    @Test
    fun unknownIsDistinctFromFailure() {
        assertEquals(CoreResultStatus.UNKNOWN, CoreResultStatus.valueOf("UNKNOWN"))
        assertEquals(CoreResultStatus.FAILED, CoreResultStatus.valueOf("FAILED"))
    }

    @Test
    fun lifecycleSnapshotKeepsUtcInstantAndVersion() {
        val now = Instant.parse("2026-12-09T00:00:00Z")
        val snapshot = LifecycleSnapshot(
            coreInstanceId = "core-1",
            lifecycleVersion = 2,
            state = CoreLifecycleState.READY,
            previousState = CoreLifecycleState.INITIALIZING,
            reasonCode = "DEPENDENCIES_READY",
            changedAtUtc = now,
            processSessionId = "session-1",
            recoveryRequired = false
        )
        assertEquals(2L, snapshot.lifecycleVersion)
        assertEquals(now, snapshot.changedAtUtc)
    }
}
