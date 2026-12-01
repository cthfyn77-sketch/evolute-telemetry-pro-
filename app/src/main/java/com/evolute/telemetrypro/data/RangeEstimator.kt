package com.evolute.telemetrypro.data

import java.time.Instant

/**
 * Estimates remaining range from a shared rolling eight-observation SOC
 * efficiency window. A telemetry outage remains one aggregate observation.
 */
class RangeEstimator {
    data class Sample(
        val odometerKm: Double,
        val socPercent: Double,
        val capturedAtMillis: Long,
        val charging: Boolean = false,
        val online: Boolean = true,
        val apiUpdatedAt: String? = null
    )

    data class Estimate(
        val rangeKm: Double,
        val socPer100Km: Double,
        val distanceWindowKm: Double,
        val source: Source
    )

    enum class Source {
        MEASURED_SOC_EFFICIENCY,
        BLENDED_SOC_EFFICIENCY,
        OEM_RANGE
    }

    private data class Interval(
        val distanceKm: Double,
        val socDropPercent: Double
    )

    private val samples = ArrayList<Sample>()
    private val maxSamples = 20_000

    @Synchronized
    fun add(sample: Sample) {
        if (!sample.odometerKm.isFinite() || !sample.socPercent.isFinite()) return
        if (sample.socPercent !in 0.0..100.0 || sample.odometerKm < 0.0) return
        val last = samples.lastOrNull()
        if (last != null && sample.capturedAtMillis <= last.capturedAtMillis) return

        // EVACONNECT may return the same vehicle snapshot on consecutive polls.
        if (sample.online && !sample.apiUpdatedAt.isNullOrBlank()) {
            val previousOnline = samples.asReversed().firstOrNull { it.online }
            val previousUpdate = previousOnline?.apiUpdatedAt
            if (previousUpdate == sample.apiUpdatedAt) return
            val previousInstant = previousUpdate?.let { runCatching { Instant.parse(it) }.getOrNull() }
            val currentInstant = runCatching { Instant.parse(sample.apiUpdatedAt) }.getOrNull()
            if (previousInstant != null && currentInstant != null &&
                !currentInstant.isAfter(previousInstant)
            ) return
        }

        samples.add(sample)
        if (samples.size > maxSamples) samples.removeAt(0)
    }

    @Suppress("UNUSED_PARAMETER")
    @Synchronized
    fun estimate(
        remainingSocPercent: Double,
        oemRangeKm: Double?,
        sessionStartedAtMillis: Long = currentSessionStartedAtMillis
    ): Estimate? {
        if (!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0) return null

        val stockRange = oemRangeKm?.takeIf { it.isFinite() && it >= 0.0 }
        val initialRate = if (remainingSocPercent > EPSILON && stockRange != null) {
            stockRange / remainingSocPercent
        } else null
        val window = SocEfficiencyWindow(initialRate)
        val intervals = buildIntervals()
        intervals.forEach { window.add(it.distanceKm, it.socDropPercent) }

        val state = window.state()
        val kmPerPercent = state.kmPerSocPercent ?: return null
        val source = when {
            state.measuredObservations == 0 -> Source.OEM_RANGE
            state.usesOemBaseline -> Source.BLENDED_SOC_EFFICIENCY
            else -> Source.MEASURED_SOC_EFFICIENCY
        }
        return Estimate(
            rangeKm = remainingSocPercent * kmPerPercent,
            socPer100Km = 100.0 / kmPerPercent,
            distanceWindowKm = intervals.takeLast(SocEfficiencyWindow.WINDOW_SIZE)
                .sumOf { it.distanceKm },
            source = source
        )
    }

    private fun buildIntervals(): List<Interval> {
        val result = ArrayList<Interval>()
        var previousOnline: Sample? = null
        var sawOffline = false
        var sawChargingDuringGap = false

        for (sample in samples) {
            if (!sample.online) {
                sawOffline = true
                if (sample.charging) sawChargingDuringGap = true
                continue
            }

            val previous = previousOnline
            if (previous == null) {
                previousOnline = sample
                sawOffline = false
                sawChargingDuringGap = false
                continue
            }

            val distance = sample.odometerKm - previous.odometerKm
            val socDrop = previous.socPercent - sample.socPercent
            val elapsed = sample.capturedAtMillis - previous.capturedAtMillis
            val isTimeGap = sawOffline || elapsed > TELEMETRY_GAP_MILLIS
            val chargingAcrossInterval = sample.charging || previous.charging || sawChargingDuringGap
            sawOffline = false
            sawChargingDuringGap = false

            if (chargingAcrossInterval) {
                previousOnline = sample
                continue
            }

            if (distance < -EPSILON) {
                // Treat a rollback as a new odometer baseline, not a negative trip.
                previousOnline = sample
                continue
            }

            if (distance <= EPSILON) {
                // A stationary SOC increase is a charge boundary; parked drain
                // is not road consumption.
                previousOnline = sample
                continue
            }

            // A large odometer jump during normal polling is an implausible
            // sample. Keep the last trusted endpoint for the next comparison.
            if (distance > NORMAL_SAMPLE_DISTANCE_KM && !isTimeGap) continue
            if (distance > MAX_INTERVAL_DISTANCE_KM) {
                previousOnline = sample
                continue
            }

            val isGap = isTimeGap || distance > NORMAL_SAMPLE_DISTANCE_KM
            if (socDrop <= EPSILON) {
                previousOnline = sample
                continue
            }
            if (!isGap && socDrop > MAX_NORMAL_INTERVAL_SOC_DROP_PERCENT) {
                previousOnline = sample
                continue
            }
            if (isGap && socDrop > MAX_GAP_INTERVAL_SOC_DROP_PERCENT) {
                previousOnline = sample
                continue
            }

            result += Interval(distance, socDrop)
            previousOnline = sample
        }
        return result
    }

    @Synchronized
    fun clear() {
        samples.clear()
    }

    companion object {
        private const val MAX_NORMAL_INTERVAL_SOC_DROP_PERCENT = 12.0
        private const val MAX_GAP_INTERVAL_SOC_DROP_PERCENT = 100.0
        private const val TELEMETRY_GAP_MILLIS = 3 * 60 * 1000L
        private const val NORMAL_SAMPLE_DISTANCE_KM = 5.0
        private const val MAX_INTERVAL_DISTANCE_KM = 300.0
        private const val EPSILON = 0.0001

        @Volatile
        private var currentSessionStartedAtMillis: Long = System.currentTimeMillis()

        @JvmStatic
        fun beginSession(atMillis: Long = System.currentTimeMillis()) {
            currentSessionStartedAtMillis = atMillis
        }
    }
}
