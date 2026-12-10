package com.evolute.telemetrypro.data

/**
 * Dashboard consumption:
 * - while a trip is open, show that trip's measured SOC/odometer consumption;
 * - between trips, show a distance-weighted average across the latest 20 completed trips.
 *
 * Energy is derived from accepted SOC drops using the app's nominal 52 kWh battery capacity.
 * The denominator is the distance covered by those same accepted SOC intervals.
 */
object HomeConsumptionAnalyzer {
    const val HISTORY_TRIP_LIMIT = 20

    data class Result(
        val valueKwhPer100Km: Double?,
        val label: String,
        val measuredTripCount: Int
    ) {
        companion object {
            fun empty() = Result(null, "Средний", 0)
        }
    }

    private data class MeasuredTrip(val energyKwh: Double, val distanceKm: Double)

    fun analyze(
        trips: List<TripHistoryAnalyzer.Trip>,
        currentDrivingState: Boolean? = null
    ): Result {
        val currentTrip = trips.asSequence()
            .filterNot { it.completed }
            .maxByOrNull { it.startedAtMs }

        val isCurrent = currentDrivingState ?: (currentTrip != null)

        // Completed-trip history is used only while the vehicle is not driving.
        val latestTrips = trips.asSequence()
            .filter { it.completed }
            .sortedByDescending { it.endedAtMs }
            .take(HISTORY_TRIP_LIMIT)
            .mapNotNull(::measuredTrip)
            .toList()

        val totalEnergyKwh = latestTrips.sumOf { it.energyKwh }
        val totalDistanceKm = latestTrips.sumOf { it.distanceKm }
        val average = if (totalDistanceKm > 0.0) {
            (totalEnergyKwh / totalDistanceKm * 100.0).takeIf { it.isFinite() && it >= 0.0 }
        } else null

        if (isCurrent) {
            val measured = currentTrip?.let(::measuredTrip)
            return Result(
                // Never substitute a stale completed-trip average while a trip is active.
                valueKwhPer100Km = measured?.let { it.energyKwh / it.distanceKm * 100.0 },
                label = "Текущий",
                measuredTripCount = if (measured == null) 0 else 1
            )
        }

        return Result(average, "Средний", latestTrips.size)
    }

    /** Same whole-trip SOC/odometer metric used by the dashboard, exposed to trip history. */
    fun measuredConsumptionKwhPer100Km(trip: TripHistoryAnalyzer.Trip): Double? =
        measuredTrip(trip)?.let { measured ->
            (measured.energyKwh / measured.distanceKm * 100.0)
                .takeIf { it.isFinite() && it >= 0.0 }
        }

    /** Distance/energy-weighted metric for a group of trips, never an arithmetic mean of trip ratios. */
    fun aggregateConsumptionKwhPer100Km(trips: List<TripHistoryAnalyzer.Trip>): Double? {
        val measured = trips.mapNotNull(::measuredTrip)
        val totalDistanceKm = measured.sumOf { it.distanceKm }
        if (totalDistanceKm <= 0.0) return null
        val totalEnergyKwh = measured.sumOf { it.energyKwh }
        return (totalEnergyKwh / totalDistanceKm * 100.0)
            .takeIf { it.isFinite() && it >= 0.0 }
    }

    private fun measuredTrip(trip: TripHistoryAnalyzer.Trip): MeasuredTrip? {
        val distanceKm = trip.efficiencyDistanceKm
        val socConsumedPercent = trip.efficiencySocConsumedPercent
        if (trip.efficiencyIntervalCount <= 0 ||
            !distanceKm.isFinite() || distanceKm <= 0.0 ||
            !socConsumedPercent.isFinite() || socConsumedPercent <= 0.0
        ) return null

        val energyKwh = socConsumedPercent * BatteryConsumptionAnalyzer.BATTERY_CAPACITY_KWH / 100.0
        return energyKwh.takeIf { it.isFinite() && it > 0.0 }?.let {
            MeasuredTrip(it, distanceKm)
        }
    }
}
