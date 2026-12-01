package com.evolute.telemetrypro.data

import java.time.Instant

/**
 * Estimates range from real distance travelled per percentage point of SOC.
 *
 * Every interval is kept as one aggregate observation. A telemetry outage
 * that spans (for example) 3% SOC remains one 3%-interval; it is never
 * expanded into synthetic 1% observations.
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
        val socDropPercent: Double,
        val capturedAtMillis: Long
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
        // Do not count a repeated vehicle-update timestamp as a new observation.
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

    @Synchronized
    fun estimate(
        remainingSocPercent: Double,
        oemRangeKm: Double?,
        sessionStartedAtMillis: Long = currentSessionStartedAtMillis
    ): Estimate? {
        if (!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0) return null

        val intervals = buildIntervals()
        // Use the persisted rolling history across foreground/background sessions.
        val candidates = intervals
        val window = selectWindow(candidates)

        if (window != null) {
            // Exponential recency weighting. The newest observation has weight 1;
            // older aggregate intervals gradually contribute less.
            var weightedDistance = 0.0
            var weightedSocDrop = 0.0
            window.forEachIndexed { index, interval ->
                val weight = Math.pow(RECENCY_WEIGHT, (window.lastIndex - index).toDouble())
                weightedDistance += interval.distanceKm * weight
                weightedSocDrop += interval.socDropPercent * weight
            }
            val kmPerPercent = weightedDistance / weightedSocDrop
            if (kmPerPercent.isFinite() && kmPerPercent > 0.0) {
                val measuredRange = remainingSocPercent * kmPerPercent
                val measuredSocPoints = window.sumOf { it.socDropPercent }
                // The first valid observation already contributes. Its influence
                // grows linearly with measured SOC history and reaches 100% at 8 pp.
                val confidence = (measuredSocPoints / MIN_CONFIDENT_SOC_PERCENT).coerceIn(0.0, 1.0)
                val stock = oemRangeKm?.takeIf { it.isFinite() && it >= 0.0 }
                val blendedRange = stock?.let { it + (measuredRange - it) * confidence }
                    ?: measuredRange
                return Estimate(
                    rangeKm = blendedRange,
                    socPer100Km = 100.0 / kmPerPercent,
                    distanceWindowKm = window.sumOf { it.distanceKm },
                    source = if (stock != null && confidence < 1.0) {
                        Source.BLENDED_SOC_EFFICIENCY
                    } else {
                        Source.MEASURED_SOC_EFFICIENCY
                    }
                )
            }
        }

        val stock = oemRangeKm?.takeIf { it.isFinite() && it >= 0.0 }
        return stock?.let {
            Estimate(
                rangeKm = it,
                socPer100Km = 0.0,
                distanceWindowKm = 0.0,
                source = Source.OEM_RANGE
            )
        }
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
            previousOnline = sample
            if (previous == null) {
                sawOffline = false
                continue
            }

            val distance = sample.odometerKm - previous.odometerKm
            val socDrop = previous.socPercent - sample.socPercent
            val elapsed = sample.capturedAtMillis - previous.capturedAtMillis
            val gap = sawOffline || elapsed > TELEMETRY_GAP_MILLIS ||
                distance > NORMAL_SAMPLE_DISTANCE_KM
            sawOffline = false

            // Charging observed at either endpoint or in persisted offline
            // markers invalidates the aggregate interval across that gap.
            val chargingAcrossInterval = sample.charging || previous.charging || sawChargingDuringGap
            sawChargingDuringGap = false
            // Charging, odometer resets, stationary SOC changes and SOC gains
            // cannot be treated as driving efficiency observations.
            if (chargingAcrossInterval) continue
            if (distance <= EPSILON || distance > MAX_INTERVAL_DISTANCE_KM) continue
            if (socDrop <= EPSILON) continue
            // A long gap may legitimately aggregate more than 12 SOC points.
            // Keep the tighter limit for ordinary polling to reject bad jumps.
            if (!gap && socDrop > MAX_NORMAL_INTERVAL_SOC_DROP_PERCENT) continue
            if (gap && socDrop > MAX_GAP_INTERVAL_SOC_DROP_PERCENT) continue

            // A large distance jump during normal polling is likely bad data.
            if (!gap && distance > NORMAL_SAMPLE_DISTANCE_KM) continue

            result.add(
                Interval(
                    distanceKm = distance,
                    socDropPercent = socDrop,
                    capturedAtMillis = sample.capturedAtMillis
                )
            )
        }
        return result
    }

    /**
     * Select whole measured intervals from newest backwards. Even one valid
     * interval is useful; confidence grows with the total measured SOC drop.
     * The window targets 12 points and never splits aggregate observations.
     */
    private fun selectWindow(intervals: List<Interval>): List<Interval>? {
        if (intervals.isEmpty()) return null
        val selected = ArrayList<Interval>()
        var socPoints = 0.0
        for (interval in intervals.asReversed()) {
            if (socPoints >= TARGET_WINDOW_SOC_PERCENT) break
            if (socPoints + interval.socDropPercent > MAX_WINDOW_SOC_PERCENT) {
                if (selected.isNotEmpty()) break
                // One legitimate aggregate interval may itself be close to the
                // 12-point target; the per-interval guard below bounds it.
            }
            selected.add(interval)
            socPoints += interval.socDropPercent
        }
        if (socPoints <= EPSILON) return null
        return selected.asReversed()
    }

    @Synchronized
    fun clear() {
        samples.clear()
    }

    companion object {
        private const val MIN_CONFIDENT_SOC_PERCENT = 8.0
        private const val TARGET_WINDOW_SOC_PERCENT = 12.0
        private const val MAX_WINDOW_SOC_PERCENT = 12.0
        private const val MAX_NORMAL_INTERVAL_SOC_DROP_PERCENT = 12.0
        private const val MAX_GAP_INTERVAL_SOC_DROP_PERCENT = 100.0
        private const val TELEMETRY_GAP_MILLIS = 3 * 60 * 1000L
        private const val NORMAL_SAMPLE_DISTANCE_KM = 5.0
        private const val MAX_INTERVAL_DISTANCE_KM = 300.0
        private const val RECENCY_WEIGHT = 0.85
        private const val EPSILON = 0.0001

        @Volatile
        private var currentSessionStartedAtMillis: Long = System.currentTimeMillis()

        @JvmStatic
        fun beginSession(atMillis: Long = System.currentTimeMillis()) {
            currentSessionStartedAtMillis = atMillis
        }
    }
}