package com.evolute.telemetrypro.data

import com.evolute.core.analytics.RangeEstimator as CoreRangeEstimator
import com.evolute.core.contracts.DataQualityStatus
import com.evolute.core.contracts.RangeInterval
import java.time.Instant

/** Android/database adapter. All range policy and forecasting remain in Kotlin Core. */
class RangeEstimator {
    data class Sample(
        val odometerKm: Double,
        val socPercent: Double,
        val capturedAtMillis: Long,
        val charging: Boolean = false,
        val online: Boolean = true,
        val apiUpdatedAt: String? = null
    )
    data class Estimate(val rangeKm: Double, val socPer100Km: Double?, val distanceWindowKm: Double, val source: Source)
    enum class Source { OEM_REMAINS_MILEAGE, CORE_RANGE_ESTIMATOR_3_SOC_CHANGES }

    private val samples = ArrayList<Sample>()
    private val maxSamples = 20_000
    private val core = CoreRangeEstimator(requiredSocChanges = 3, maxSocDropPerKmPercent = 20.0)

    @Synchronized
    fun add(sample: Sample) {
        if (!sample.odometerKm.isFinite() || !sample.socPercent.isFinite() ||
            sample.socPercent !in 0.0..100.0 || sample.odometerKm < 0.0
        ) return
        val last = samples.lastOrNull()
        if (last != null && sample.capturedAtMillis <= last.capturedAtMillis) return
        if (sample.online && !sample.apiUpdatedAt.isNullOrBlank()) {
            val previous = samples.asReversed().firstOrNull { it.online }?.apiUpdatedAt
            if (previous == sample.apiUpdatedAt) return
            val previousInstant = previous?.let { runCatching { Instant.parse(it) }.getOrNull() }
            val nextInstant = runCatching { Instant.parse(sample.apiUpdatedAt) }.getOrNull()
            if (previousInstant != null && nextInstant != null && !nextInstant.isAfter(previousInstant)) return
        }
        samples.add(sample)
        if (samples.size > maxSamples) samples.removeAt(0)
    }

    @Synchronized
    fun estimate(remainingSocPercent: Double, oemRangeKm: Double?): Estimate? {
        if (!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0) return null
        val intervals = buildList {
            var anchor: Sample? = samples.firstOrNull()
            for (next in samples.drop(1)) {
                val previous = anchor
                if (previous == null) {
                    anchor = next
                    continue
                }
                val elapsed = next.capturedAtMillis - previous.capturedAtMillis
                val distance = next.odometerKm - previous.odometerKm
                val drop = previous.socPercent - next.socPercent
                val invalidSegment = !previous.online || !next.online ||
                    previous.charging || next.charging || elapsed <= 0L || elapsed > 90_000L ||
                    distance < 0.0
                if (invalidSegment || drop < 0.0) {
                    anchor = next
                    continue
                }
                if (drop == 0.0) continue
                val stationary = distance <= 0.0
                val plausible = !stationary && drop / distance <= 20.0
                add(
                    RangeInterval(
                        distance, drop,
                        if (plausible) DataQualityStatus.VALID else DataQualityStatus.SUSPECT,
                        containsCharging = false,
                        odometerRollback = false,
                        telemetryGap = false,
                        stationarySocDrop = stationary
                    )
                )
                // Every SOC change closes one measured event. Stable-SOC samples before
                // the change remain part of its odometer distance.
                anchor = next
            }
        }
        val result = core.estimate(
            remainingSocPercent, intervals,
            oemRangeKm?.takeIf { it.isFinite() && it >= 0.0 }
        )
        val range = result.rangeKm ?: return null
        if (result.source == "OEM_REMAINS_MILEAGE") {
            return Estimate(range, null, 0.0, Source.OEM_REMAINS_MILEAGE)
        }
        val valid = intervals.filter {
            it.quality == DataQualityStatus.VALID &&
                it.distanceKm > 0.0 && it.socDropPercent > 0.0
        }.takeLast(3)
        val kmPerSocPercent = valid.map { it.distanceKm / it.socDropPercent }.average()
        return Estimate(
            range,
            if (kmPerSocPercent > 0.0) 100.0 / kmPerSocPercent else null,
            valid.sumOf { it.distanceKm },
            Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES
        )
    }

    @Synchronized
    fun clear() { samples.clear() }
}
