package com.evolute.core.analytics

import com.evolute.core.contracts.*
import java.time.Instant

/**
 * Estimates range from the three latest valid measured SOC changes.
 * Each observation is an odometer delta paired with the SOC delta over the same period.
 */
class RangeEstimator(
    private val requiredSocChanges: Int = 3,
    private val maxSocDropPerKmPercent: Double = 20.0,
    private val clock: () -> Instant = Instant::now
) {
    fun estimate(currentSocPercent: Double, intervals: List<RangeInterval>, oemRangeKm: Double?): RangeEstimate {
        val valid = intervals.filter {
            it.distanceKm.isFinite() && it.distanceKm > 0.0 &&
                it.socDropPercent.isFinite() && it.socDropPercent > 0.0 &&
                it.socDropPercent / it.distanceKm <= maxSocDropPerKmPercent &&
                it.quality == DataQualityStatus.VALID &&
                !it.containsCharging &&
                !it.odometerRollback &&
                !it.telemetryGap &&
                !it.stationarySocDrop
        }.takeLast(requiredSocChanges)

        // The API may deliver a whole trip as one consolidated SOC delta
        // (for example 13 km and 5%). Count measured percentage points, not
        // database rows: one validated 5% interval contains five SOC changes.
        val measuredSocChangePercent = valid.sumOf { it.socDropPercent }
        if (measuredSocChangePercent + 0.0001 < requiredSocChanges.toDouble()) {
            return RangeEstimate(
                oemRangeKm,
                "OEM_REMAINS_MILEAGE",
                valid.size,
                clock(),
                if (oemRangeKm == null) DataQualityStatus.MISSING else DataQualityStatus.VALID
            )
        }

        if (!currentSocPercent.isFinite() || currentSocPercent !in 0.0..100.0) {
            return RangeEstimate(null, "CORE_RANGE_ESTIMATOR", valid.size, clock(), DataQualityStatus.INVALID)
        }
        val kmPerSocPercent = valid.map { it.distanceKm / it.socDropPercent }.average()
        if (!kmPerSocPercent.isFinite() || kmPerSocPercent <= 0.0) {
            return RangeEstimate(null, "CORE_RANGE_ESTIMATOR", valid.size, clock(), DataQualityStatus.INVALID)
        }
        return RangeEstimate(
            currentSocPercent * kmPerSocPercent,
            "CORE_RANGE_ESTIMATOR_3_SOC_CHANGES",
            valid.size,
            clock(),
            DataQualityStatus.VALID
        )
    }

    fun estimateEnergyKwh(socDropPercent: Double, nominalCapacityKwh: Double = 52.0): Double? =
        if (socDropPercent.isFinite() && socDropPercent in 0.0..100.0) {
            nominalCapacityKwh * socDropPercent / 100.0
        } else null
}
