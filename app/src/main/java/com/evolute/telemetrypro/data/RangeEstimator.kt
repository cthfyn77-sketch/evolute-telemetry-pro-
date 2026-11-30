package com.evolute.telemetrypro.data

/**
 * Estimates driving range from net SOC change at one-kilometre odometer
 * checkpoints. Historical data provides an immediate startup estimate;
 * the active eight-kilometre window then replaces that baseline kilometre
 * by kilometre. Telemetry outages seed the active window with eight
 * reconstructed intervals, which are subsequently replaced by real data.
 */
class RangeEstimator {
    data class Sample(
        val odometerKm: Double,
        val socPercent: Double,
        val capturedAtMillis: Long,
        val charging: Boolean = false,
        val online: Boolean = true
    )

    data class Estimate(
        val rangeKm: Double,
        val socPer100Km: Double,
        val distanceWindowKm: Double,
        val source: Source
    )

    enum class Source {
        MEASURED_1_KM,
        RECOVERED_GAP,
        DEFAULT_3_5_KM_PER_PERCENT,
        LAST_VALID
    }

    private data class Interval(
        val consumedSocPercent: Double,
        val capturedAtMillis: Long,
        val recovered: Boolean = false,
        val defaulted: Boolean = false
    )

    private data class BuiltHistory(
        val intervals: List<Interval>,
        val lastBoundaryAtMillis: Long?
    )

    private val samples = ArrayList<Sample>()
    private val maxSamples = 20_000
    private var pendingRollback: Sample? = null

    @Synchronized
    fun add(sample: Sample) {
        if (!sample.odometerKm.isFinite() || !sample.socPercent.isFinite()) return
        if (sample.socPercent !in 0.0..100.0 || sample.odometerKm < 0.0) return

        val last = samples.lastOrNull()
        if (last == null) {
            append(sample)
            return
        }
        if (sample.capturedAtMillis <= last.capturedAtMillis) return

        // Offline rows are retained as continuity markers. Their SOC and
        // odometer values are not used; the next online row is compared with
        // the last trustworthy online row to reconstruct the outage.
        if (!sample.online || !last.online) {
            pendingRollback = null
            append(sample)
            return
        }

        val pending = pendingRollback
        if (pending != null) {
            if (sample.capturedAtMillis <= pending.capturedAtMillis) return
            when {
                sample.odometerKm < pending.odometerKm - EPSILON -> {
                    pendingRollback = sample
                    return
                }
                sample.odometerKm < last.odometerKm - EPSILON &&
                    sample.odometerKm >= pending.odometerKm - EPSILON &&
                    sample.odometerKm - pending.odometerKm <= MAX_SAMPLE_DISTANCE_KM &&
                    sample.socPercent - pending.socPercent >= -MAX_SOC_DROP_PERCENT -> {
                    // Confirmed odometer reset: keep the new baseline, but do
                    // not turn the reset itself into a driving interval.
                    pendingRollback = null
                    append(sample)
                    return
                }
                else -> pendingRollback = null
            }
        }

        val currentLast = samples.last()
        val distance = sample.odometerKm - currentLast.odometerKm
        if (distance < -EPSILON) {
            pendingRollback = sample
            return
        }

        val elapsed = sample.capturedAtMillis - currentLast.capturedAtMillis
        val isGap = elapsed > TELEMETRY_GAP_MILLIS || distance > MAX_SAMPLE_DISTANCE_KM
        if (distance > MAX_SAMPLE_DISTANCE_KM && elapsed <= TELEMETRY_GAP_MILLIS) return
        // A large SOC drop is rejected during normal telemetry, but is allowed
        // across a genuine gap where it represents the aggregate lost period.
        if (!isGap && sample.socPercent - currentLast.socPercent < -MAX_SOC_DROP_PERCENT) return

        append(sample)
    }

    private fun append(sample: Sample) {
        samples.add(sample)
        if (samples.size > maxSamples) samples.removeAt(0)
    }

    /**
     * @param sessionStartedAtMillis timestamp of the current foreground app
     * session. Before the first new kilometre, the last 20 historical
     * intervals are used. Once new intervals arrive, the active window is
     * formed from the required tail of history plus the new intervals.
     */
    @Synchronized
    fun estimate(
        remainingSocPercent: Double,
        oemRangeKm: Double?,
        sessionStartedAtMillis: Long = currentSessionStartedAtMillis
    ): Estimate? {
        if (!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0) return null

        val built = buildIntervals()
        val allIntervals = built.intervals
        val activeStart = when {
            built.lastBoundaryAtMillis != null &&
                built.lastBoundaryAtMillis > sessionStartedAtMillis -> built.lastBoundaryAtMillis
            else -> sessionStartedAtMillis
        }
        val historical = allIntervals.filter { it.capturedAtMillis < activeStart }
        val active = allIntervals.filter { it.capturedAtMillis >= activeStart }

        val selected = when {
            active.isEmpty() -> {
                if (historical.size >= MIN_VALID_INTERVALS) {
                    historical.takeLast(INITIAL_WINDOW_INTERVALS)
                } else {
                    defaultIntervals(ACTIVE_WINDOW_INTERVALS)
                }
            }
            active.size >= ACTIVE_WINDOW_INTERVALS -> active.takeLast(ACTIVE_WINDOW_INTERVALS)
            else -> {
                val needed = ACTIVE_WINDOW_INTERVALS - active.size
                val baseline = if (historical.size >= MIN_VALID_INTERVALS) {
                    historical.takeLast(needed)
                } else {
                    defaultIntervals(needed)
                }
                baseline + active.takeLast(ACTIVE_WINDOW_INTERVALS)
            }
        }

        val averagePerKm = selected.map { it.consumedSocPercent }.average()
        if (!averagePerKm.isFinite() || averagePerKm <= EPSILON) {
            val previous = lastPositiveWindow(
                allIntervals = allIntervals,
                activeIntervalCount = active.size
            )
            if (previous != null) {
                return createEstimate(
                    remainingSocPercent = remainingSocPercent,
                    averagePerKm = previous.map { it.consumedSocPercent }.average(),
                    distanceWindowKm = previous.size * STEP_KM,
                    source = Source.LAST_VALID
                )
            }
            return fallbackEstimate(remainingSocPercent)
        }

        val source = when {
            selected.any { it.defaulted } -> Source.DEFAULT_3_5_KM_PER_PERCENT
            selected.any { it.recovered } -> Source.RECOVERED_GAP
            else -> Source.MEASURED_1_KM
        }
        return createEstimate(
            remainingSocPercent = remainingSocPercent,
            averagePerKm = averagePerKm,
            distanceWindowKm = selected.size * STEP_KM,
            source = source
        )
    }

    private fun buildIntervals(): BuiltHistory {
        val intervals = ArrayList<Interval>()
        var lastOnline: Sample? = null
        var sawOffline = false
        var baselineDistance = 0.0
        var baselineSoc = 0.0
        var nextCheckpoint = 0.0
        var hasBaseline = false
        var lastBoundaryAtMillis: Long? = null

        fun resetBaseline(sample: Sample) {
            baselineDistance = sample.odometerKm
            baselineSoc = sample.socPercent
            nextCheckpoint = baselineDistance + STEP_KM
            hasBaseline = true
        }

        for (sample in samples) {
            if (!sample.online) {
                sawOffline = true
                continue
            }

            val previous = lastOnline
            if (previous == null) {
                lastOnline = sample
                resetBaseline(sample)
                sawOffline = false
                continue
            }

            val distance = sample.odometerKm - previous.odometerKm
            val elapsed = sample.capturedAtMillis - previous.capturedAtMillis
            val socChange = sample.socPercent - previous.socPercent

            // Charging is a SOC baseline change, not driving consumption.
            // A positive SOC change while stationary also detects a completed
            // charge when the app was closed and missed the charging flag.
            if (sample.charging || previous.charging ||
                (distance <= EPSILON && socChange > EPSILON)
            ) {
                lastBoundaryAtMillis = sample.capturedAtMillis
                lastOnline = sample
                resetBaseline(sample)
                sawOffline = false
                continue
            }

            if (distance < -EPSILON) {
                lastBoundaryAtMillis = sample.capturedAtMillis
                lastOnline = sample
                resetBaseline(sample)
                sawOffline = false
                continue
            }

            val isGap = sawOffline ||
                elapsed > TELEMETRY_GAP_MILLIS ||
                distance > MAX_SAMPLE_DISTANCE_KM

            if (isGap) {
                if (distance > EPSILON) {
                    val averageForLostPeriod = (previous.socPercent - sample.socPercent) / distance
                    if (averageForLostPeriod.isFinite()) {
                        repeat(ACTIVE_WINDOW_INTERVALS) {
                            intervals.add(
                                Interval(
                                    consumedSocPercent = averageForLostPeriod,
                                    capturedAtMillis = sample.capturedAtMillis,
                                    recovered = true
                                )
                            )
                        }
                    }
                }
                lastBoundaryAtMillis = sample.capturedAtMillis
                lastOnline = sample
                resetBaseline(sample)
                sawOffline = false
                continue
            }

            if (distance <= EPSILON) {
                // A SOC drop while parked is not attributed to road distance.
                // Rebase at the latest stationary reading.
                if (socChange < -EPSILON) resetBaseline(sample)
                lastOnline = sample
                continue
            }

            // Ignore an implausible normal-telemetry SOC jump; across a gap,
            // the aggregate change above is deliberately retained.
            if (kotlin.math.abs(socChange) > MAX_SOC_DROP_PERCENT) continue

            if (!hasBaseline) resetBaseline(previous)

            while (nextCheckpoint <= sample.odometerKm + EPSILON) {
                if (nextCheckpoint > previous.odometerKm + EPSILON) {
                    val fraction = ((nextCheckpoint - previous.odometerKm) / distance)
                        .coerceIn(0.0, 1.0)
                    val checkpointSoc = previous.socPercent + socChange * fraction
                    val consumed = baselineSoc - checkpointSoc
                    if (consumed.isFinite() &&
                        baselineSoc in 0.0..100.0 &&
                        checkpointSoc in 0.0..100.0
                    ) {
                        val fractionOfTime = fraction
                        val intervalTime = previous.capturedAtMillis +
                            ((sample.capturedAtMillis - previous.capturedAtMillis) * fractionOfTime).toLong()
                        intervals.add(
                            Interval(
                                consumedSocPercent = consumed,
                                capturedAtMillis = intervalTime
                            )
                        )
                    }
                    baselineDistance = nextCheckpoint
                    baselineSoc = checkpointSoc
                    nextCheckpoint = baselineDistance + STEP_KM
                } else {
                    nextCheckpoint += STEP_KM
                }
            }
            lastOnline = sample
        }

        return BuiltHistory(intervals, lastBoundaryAtMillis)
    }

    private fun lastPositiveWindow(
        allIntervals: List<Interval>,
        activeIntervalCount: Int
    ): List<Interval>? {
        val excludedTail = if (activeIntervalCount == 0) {
            ACTIVE_WINDOW_INTERVALS
        } else {
            activeIntervalCount.coerceAtMost(ACTIVE_WINDOW_INTERVALS)
        }
        val candidates = allIntervals
            .dropLast(minOf(excludedTail, allIntervals.size))
            .takeLast(INITIAL_WINDOW_INTERVALS)
            .windowed(MIN_VALID_INTERVALS)
            .asReversed()
        return candidates.firstOrNull { window ->
            val average = window.map { it.consumedSocPercent }.average()
            average.isFinite() && average > EPSILON
        }
    }

    private fun defaultIntervals(count: Int): List<Interval> =
        List(count.coerceAtLeast(0)) {
            Interval(
                consumedSocPercent = DEFAULT_SOC_PER_KM,
                capturedAtMillis = Long.MIN_VALUE + it,
                defaulted = true
            )
        }

    private fun fallbackEstimate(remainingSocPercent: Double): Estimate =
        createEstimate(
            remainingSocPercent = remainingSocPercent,
            averagePerKm = DEFAULT_SOC_PER_KM,
            distanceWindowKm = ACTIVE_WINDOW_INTERVALS * STEP_KM,
            source = Source.DEFAULT_3_5_KM_PER_PERCENT
        )

    private fun createEstimate(
        remainingSocPercent: Double,
        averagePerKm: Double,
        distanceWindowKm: Double,
        source: Source
    ): Estimate {
        val range = if (remainingSocPercent <= EPSILON) {
            0.0
        } else {
            remainingSocPercent / averagePerKm
        }
        return Estimate(
            rangeKm = range,
            socPer100Km = averagePerKm * 100.0,
            distanceWindowKm = distanceWindowKm,
            source = source
        )
    }

    @Synchronized
    fun clear() {
        samples.clear()
        pendingRollback = null
    }

    companion object {
        private const val STEP_KM = 1.0
        private const val MIN_VALID_INTERVALS = 8
        private const val INITIAL_WINDOW_INTERVALS = 20
        private const val ACTIVE_WINDOW_INTERVALS = 8
        private const val DEFAULT_KM_PER_SOC_PERCENT = 3.5
        private const val DEFAULT_SOC_PER_KM = 1.0 / DEFAULT_KM_PER_SOC_PERCENT
        private const val EPSILON = 0.0001
        private const val TELEMETRY_GAP_MILLIS = 3 * 60 * 1000L
        private const val MAX_SAMPLE_DISTANCE_KM = 5.0
        private const val MAX_SOC_DROP_PERCENT = 20.0

        @Volatile
        private var currentSessionStartedAtMillis: Long = System.currentTimeMillis()

        /** Starts a new rolling-estimation session when the app returns to foreground. */
        @JvmStatic
        fun beginSession(atMillis: Long = System.currentTimeMillis()) {
            currentSessionStartedAtMillis = atMillis
        }
    }
}
