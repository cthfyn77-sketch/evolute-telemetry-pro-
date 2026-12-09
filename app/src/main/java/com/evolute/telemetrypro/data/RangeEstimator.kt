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
            for (index in 1 until samples.size) {
                val previous = samples[index - 1]
                val next = samples[index]
                val distance = next.odometerKm - previous.odometerKm
                val drop = previous.socPercent - next.socPercent
                val charging = previous.charging || next.charging
                val rollback = distance < 0.0
                val stationary = distance == 0.0 && drop > 0.0
                val offline = !previous.online || !next.online
                val elapsed = next.capturedAtMillis - previous.capturedAtMillis
                val telemetryGap = elapsed > 90_000L
                val valid = distance > 0.0 && drop > 0.0 && drop / distance <= 20.0 &&
                    !charging && !rollback && !stationary && !offline && !telemetryGap && elapsed > 0L
                add(
                    RangeInterval(
                        distance, drop,
                        if (valid) DataQualityStatus.VALID else DataQualityStatus.SUSPECT,
                        charging, rollback, telemetryGap, stationary
                    )
                )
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
