package com.evolute.core.runtime

import com.evolute.core.contracts.CoreLifecycleState
import com.evolute.core.contracts.CoreResult
import com.evolute.core.contracts.CoreError
import com.evolute.core.contracts.CoreErrorCode
import com.evolute.core.contracts.LifecycleSnapshot
import com.evolute.core.contracts.LifecycleTransitionRequest
import java.time.Instant
import java.util.UUID

class LifecycleCoordinator(
    private val coreInstanceId: String,
    private val processSessionId: String = UUID.randomUUID().toString(),
    private val clock: () -> Instant = Instant::now
) {
    private val lock = Any()
    private var current = LifecycleSnapshot(
        coreInstanceId = coreInstanceId,
        lifecycleVersion = 0,
        state = CoreLifecycleState.NEW,
        previousState = null,
        reasonCode = "CREATED",
        changedAtUtc = clock(),
        processSessionId = processSessionId,
        recoveryRequired = false
    )

    fun snapshot(): LifecycleSnapshot = synchronized(lock) { current }

    fun transition(request: LifecycleTransitionRequest): CoreResult<LifecycleSnapshot> =
        synchronized(lock) {
            if (request.expectedVersion != current.lifecycleVersion) {
                return@synchronized CoreResult.Rejected(
                    CoreError(CoreErrorCode.CONFLICT, "LIFECYCLE_VERSION_CONFLICT")
                )
            }
            if (request.target !in allowedTransitions.getValue(current.state)) {
                return@synchronized CoreResult.Rejected(
                    CoreError(CoreErrorCode.CONFLICT, "LIFECYCLE_TRANSITION_NOT_ALLOWED")
                )
            }
            val next = LifecycleSnapshot(
                coreInstanceId = coreInstanceId,
                lifecycleVersion = current.lifecycleVersion + 1,
                state = request.target,
                previousState = current.state,
                reasonCode = request.reasonCode,
                changedAtUtc = clock(),
                processSessionId = processSessionId,
                recoveryRequired = request.recoveryRequired,
                activeRestrictions = request.activeRestrictions.toSet()
            )
            current = next
            CoreResult.Success(next)
        }

    private companion object {
        val allowedTransitions = mapOf(
            CoreLifecycleState.NEW to setOf(CoreLifecycleState.INITIALIZING),
            CoreLifecycleState.INITIALIZING to setOf(
                CoreLifecycleState.READY, CoreLifecycleState.DEGRADED,
                CoreLifecycleState.BLOCKED, CoreLifecycleState.FAILED
            ),
            CoreLifecycleState.READY to setOf(
                CoreLifecycleState.DEGRADED, CoreLifecycleState.STOPPING,
                CoreLifecycleState.RECOVERING, CoreLifecycleState.BLOCKED,
                CoreLifecycleState.FAILED
            ),
            CoreLifecycleState.DEGRADED to setOf(
                CoreLifecycleState.READY, CoreLifecycleState.STOPPING,
                CoreLifecycleState.RECOVERING, CoreLifecycleState.BLOCKED
            ),
            CoreLifecycleState.RECOVERING to setOf(
                CoreLifecycleState.READY, CoreLifecycleState.DEGRADED,
                CoreLifecycleState.BLOCKED, CoreLifecycleState.FAILED
            ),
            CoreLifecycleState.BLOCKED to setOf(
                CoreLifecycleState.INITIALIZING, CoreLifecycleState.RECOVERING,
                CoreLifecycleState.STOPPING
            ),
            CoreLifecycleState.STOPPING to setOf(CoreLifecycleState.STOPPED),
            CoreLifecycleState.STOPPED to emptySet(),
            CoreLifecycleState.FAILED to emptySet()
        )
    }
}
