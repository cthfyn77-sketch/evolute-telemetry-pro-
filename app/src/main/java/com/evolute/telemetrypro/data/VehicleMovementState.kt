package com.evolute.telemetrypro.data

/**
 * Resolves the displayed vehicle state from the latest online EVACONNECT sample.
 * READY is deliberately not consulted: ignition and parked are the only drive-state signals.
 */
object VehicleMovementState {
    data class Sample(
        val capturedAtMs: Long,
        val online: Boolean,
        val ignition: Boolean?,
        val parked: Boolean?
    )

    enum class State { IN_TRANSIT, READY_TO_DRIVE, IGNITION_OFF, UNKNOWN }

    fun analyze(samples: List<Sample>): State {
        val latest = samples.asSequence()
            .filter { it.capturedAtMs > 0L }
            .sortedBy { it.capturedAtMs }
            .lastOrNull { it.online } ?: return State.UNKNOWN

        return when (latest.ignition) {
            true -> when (latest.parked) {
                false -> State.IN_TRANSIT
                true -> State.READY_TO_DRIVE
                null -> State.UNKNOWN
            }
            false -> State.IGNITION_OFF
            null -> State.UNKNOWN
        }
    }
}
