package com.evolute.core.runtime

import com.evolute.core.contracts.CoreLifecycleState
import com.evolute.core.contracts.CoreResult
import com.evolute.core.contracts.LifecycleTransitionRequest
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class LifecycleCoordinatorTest {
    @Test
    fun permitsOnlyDeclaredTransitionsAndIncrementsVersion() {
        var time = Instant.parse("2026-12-09T00:00:00Z")
        val coordinator = LifecycleCoordinator("core-test", clock = { time })
        val first = coordinator.transition(
            LifecycleTransitionRequest(0, CoreLifecycleState.INITIALIZING, "START")
        )
        assertTrue(first is CoreResult.Success)
        time = time.plusSeconds(1)
        val second = coordinator.transition(
            LifecycleTransitionRequest(1, CoreLifecycleState.READY, "DEPENDENCIES_READY")
        )
        assertTrue(second is CoreResult.Success)
        assertEquals(2L, coordinator.snapshot().lifecycleVersion)
        assertEquals(CoreLifecycleState.READY, coordinator.snapshot().state)
    }

    @Test
    fun rejectsStaleVersionAndIllegalTransition() {
        val coordinator = LifecycleCoordinator("core-test")
        assertTrue(coordinator.transition(
            LifecycleTransitionRequest(1, CoreLifecycleState.READY)
        ) is CoreResult.Rejected)
        assertTrue(coordinator.transition(
            LifecycleTransitionRequest(0, CoreLifecycleState.STOPPED)
        ) is CoreResult.Rejected)
    }
}
