package com.evolute.telemetrypro.data

/** Current trip-active state from ignition and parking signals only. */
object VehicleMovementState {
    data class Sample(
        val capturedAtMs: Long,
        val online: Boolean,
        val ignitionOn: Boolean?,
        val parked: Boolean?
    )

    enum class State { IN_TRANSIT, READY_TO_DRIVE, PARKED, UNKNOWN }

    fun analyze(samples: List<Sample>): State {
        val latest = samples.asSequence()
            .filter { it.capturedAtMs > 0L }
            .maxByOrNull { it.capturedAtMs }
            ?: return State.UNKNOWN
        if (!latest.online) return State.UNKNOWN
        return when {
            latest.ignitionOn == false || latest.parked == true -> State.PARKED
            latest.ignitionOn == true && latest.parked == false -> State.IN_TRANSIT
            else -> State.UNKNOWN
        }
    }
}