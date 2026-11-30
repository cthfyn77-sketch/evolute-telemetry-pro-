package com.evolute.telemetrypro.data

/**
 * READY describes permission to drive, not actual movement.
 * Movement is confirmed only by a fresh, plausible odometer increase between
 * consecutive online READY samples, outside a charging session.
 */
object VehicleMovementState {
    const val MAX_SAMPLE_GAP_MS = 90_000L
    const val MOVEMENT_HOLD_MS = 120_000L
    const val MIN_MOVEMENT_DELTA_KM = 0.05
    const val MAX_PLAUSIBLE_DELTA_KM = 5.0

    data class Sample(
        val capturedAtMs: Long,
        val online: Boolean,
        val ready: Boolean?,
        val odometerKm: Double,
        val charging: Boolean = false
    )

    enum class State { IN_TRANSIT, READY_TO_DRIVE, PARKED, UNKNOWN }

    fun analyze(samples: List<Sample>): State {
        val ordered = samples.asSequence()
            .filter { it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 }
            .sortedBy { it.capturedAtMs }
            .toList()
        val latest = ordered.lastOrNull { it.online } ?: return State.UNKNOWN

        return when (latest.ready) {
            false -> State.PARKED
            null -> State.UNKNOWN
            true -> {
                val lastMovementAt = ordered.zipWithNext().asSequence()
                    .mapNotNull { (previous, current) ->
                        val elapsed = current.capturedAtMs - previous.capturedAtMs
                        val delta = current.odometerKm - previous.odometerKm
                        if (previous.online && current.online &&
                            previous.ready == true && current.ready == true &&
                            !previous.charging && !current.charging &&
                            elapsed in 1..MAX_SAMPLE_GAP_MS &&
                            delta >= MIN_MOVEMENT_DELTA_KM &&
                            delta <= MAX_PLAUSIBLE_DELTA_KM
                        ) current.capturedAtMs else null
                    }
                    .lastOrNull()
                if (lastMovementAt != null &&
                    latest.capturedAtMs - lastMovementAt <= MOVEMENT_HOLD_MS
                ) State.IN_TRANSIT else State.READY_TO_DRIVE
            }
        }
    }
}
