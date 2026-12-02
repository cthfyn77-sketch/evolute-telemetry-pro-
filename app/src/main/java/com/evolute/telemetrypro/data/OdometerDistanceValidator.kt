package com.evolute.telemetrypro.data

/**
 * One plausibility rule shared by trip history and daily mileage.
 *
 * The odometer is displayed with 0.1 km precision, so one tenth of a kilometre
 * is allowed as rounding tolerance in addition to the configured speed limit.
 * There is deliberately no multi-kilometre minimum allowance: short intervals
 * must not make large jumps look valid.
 */
internal object OdometerDistanceValidator {
    private const val MAX_PLAUSIBLE_SPEED_KMH = 180.0
    private const val ODOMETER_RESOLUTION_KM = 0.1

    fun isPlausible(deltaKm: Double, elapsedMs: Long): Boolean {
        if (!deltaKm.isFinite() || deltaKm <= 0.0 || elapsedMs <= 0L) return false
        val timeBasedLimit = elapsedMs / 3_600_000.0 * MAX_PLAUSIBLE_SPEED_KMH
        return deltaKm <= timeBasedLimit + ODOMETER_RESOLUTION_KM + 1e-9
    }
}
