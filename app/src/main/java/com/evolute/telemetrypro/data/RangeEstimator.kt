package com.evolute.telemetrypro.data

import com.evolute.core.analytics.RangeEstimator as CoreRangeEstimator
import com.evolute.core.contracts.DataQualityStatus
import com.evolute.core.contracts.RangeInterval
import com.evolute.telemetrypro.data.SocConsumptionEngine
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
        if (sample.capturedAtMillis <= 0L ||
            !sample.odometerKm.isFinite() || !sample.socPercent.isFinite() ||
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
        // Reuse the same SOC-change event stream as trip consumption. The shared
        // engine validates reconnect gaps: SOC rise across a gap is excluded as
        // possible charging; a flat/falling SOC may retain the odometer delta.
        val events = SocConsumptionEngine.analyze(
            samples.map { sample ->
                SocConsumptionEngine.Sample(
                    capturedAtMs = sample.capturedAtMillis,
                    odometerKm = sample.odometerKm,
                    socPercent = sample.socPercent,
                    online = sample.online,
                    charging = sample.charging
                )
            },
            maxSampleGapMs = 3 * 60_000L,
            maxIntervalDistanceKm = 300.0,
            minimumIntervalDistanceKm = 0.0
        )
        val intervals = events.intervals.map { event ->
            RangeInterval(
                distanceKm = event.distanceKm,
                socDropPercent = event.socDropPercent,
                quality = if (event.distanceKm > 0.0 && event.socDropPercent > 0.0) {
                    DataQualityStatus.VALID
                } else {
                    DataQualityStatus.SUSPECT
                },
                containsCharging = false,
                odometerRollback = false,
                // A gap interval reaches this adapter only after the shared engine
                // has checked the reconnect SOC delta and accepted its distance.
                telemetryGap = false,
                stationarySocDrop = event.distanceKm <= 0.0
            )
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
