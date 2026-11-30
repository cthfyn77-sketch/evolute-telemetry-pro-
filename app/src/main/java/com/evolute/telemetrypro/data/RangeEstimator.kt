package com.evolute.telemetrypro.data

/**
 * Estimates driving range from measured SOC consumption at whole-kilometre
 * odometer checkpoints. The active segment is measured independently from
 * earlier history so a new trip/charge/outage can adapt without losing the
 * last useful estimate while fewer than eight new kilometres are available.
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

    enum class Source { MEASURED_1_KM }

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
                    // The rollback candidate confirms the odometer reset only;
                    // it must not become a consumption interval in the new segment.
                    pendingRollback = null
                    append(sample)
                    return
                }
                else -> pendingRollback = null
            }
        }

        val currentLast = samples.last()
        if (sample.odometerKm < currentLast.odometerKm - EPSILON) {
            pendingRollback = sample
            return
        }

        val elapsed = sample.capturedAtMillis - currentLast.capturedAtMillis
        val distance = sample.odometerKm - currentLast.odometerKm
        if (distance > MAX_SAMPLE_DISTANCE_KM && elapsed <= TELEMETRY_GAP_MILLIS) return
        if (sample.socPercent - currentLast.socPercent < -MAX_SOC_DROP_PERCENT) return

        append(sample)
    }

    private fun append(sample: Sample) {
        samples.add(sample)
        if (samples.size > maxSamples) samples.removeAt(0)
    }

    @Synchronized
    fun estimate(remainingSocPercent: Double, oemRangeKm: Double?): Estimate? {
        if (!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0) return null
        if (samples.size < 2) return null

        var baselineDistance = samples.first().odometerKm
        var baselineSoc = samples.first().socPercent
        var nextCheckpoint = baselineDistance + STEP_KM

        // completed intervals in the current uninterrupted segment
        val activeIntervals = mutableListOf<Double>()
        // most recent valid intervals from before the current segment
        var previousIntervals = mutableListOf<Double>()

        fun beginSegment(distance: Double, soc: Double, keepPrevious: Boolean = true) {
            if (keepPrevious) {
                previousIntervals = (previousIntervals + activeIntervals)
                    .takeLast(MAX_WINDOW_INTERVALS).toMutableList()
            } else {
                previousIntervals.clear()
            }
            activeIntervals.clear()
            baselineDistance = distance
            baselineSoc = soc
            nextCheckpoint = baselineDistance + STEP_KM
        }

        for (index in 1 until samples.size) {
            val previous = samples[index - 1]
            val current = samples[index]
            val distance = current.odometerKm - previous.odometerKm

            if (!previous.online || !current.online) {
                beginSegment(current.odometerKm, current.socPercent)
                continue
            }

            if (previous.charging || current.charging) {
                beginSegment(current.odometerKm, current.socPercent)
                continue
            }

            if (current.capturedAtMillis - previous.capturedAtMillis > TELEMETRY_GAP_MILLIS) {
                beginSegment(current.odometerKm, current.socPercent)
                continue
            }

            val socChange = current.socPercent - previous.socPercent
            if (socChange >= SOC_RISE_RESET_PERCENT) {
                beginSegment(current.odometerKm, current.socPercent)
                continue
            }

            if (distance < -EPSILON) {
                beginSegment(current.odometerKm, current.socPercent)
                continue
            }

            if (distance <= EPSILON) {
                if (socChange > EPSILON) {
                    // A small stationary SOC rise is tolerated as noise/regen:
                    // restart the learning window, but keep the pre-rise SOC
                    // as the start of the next driven kilometre.
                    beginSegment(current.odometerKm, baselineSoc, keepPrevious = false)
                } else if (socChange < -EPSILON) {
                    // A parked SOC drop is not driving consumption.
                    baselineSoc = current.socPercent
                }
                continue
            }

            while (nextCheckpoint <= current.odometerKm + EPSILON) {
                if (nextCheckpoint > previous.odometerKm + EPSILON) {
                    val fraction = ((nextCheckpoint - previous.odometerKm) / distance)
                        .coerceIn(0.0, 1.0)
                    val checkpointSoc = previous.socPercent +
                        (current.socPercent - previous.socPercent) * fraction
                    val consumed = baselineSoc - checkpointSoc

                    if (consumed >= -EPSILON && consumed.isFinite() &&
                        baselineSoc in 0.0..100.0 && checkpointSoc in 0.0..100.0
                    ) {
                        activeIntervals.add(consumed.coerceAtLeast(0.0))
                        if (activeIntervals.size > MAX_WINDOW_INTERVALS) {
                            activeIntervals.removeAt(0)
                        }
                    }
                    baselineDistance = nextCheckpoint
                    baselineSoc = checkpointSoc
                }
                nextCheckpoint += STEP_KM
            }
        }

        // During the first seven kilometres after a boundary, combine only
        // the latest historical intervals needed to reach the eight-km
        // minimum. Once eight new intervals exist, they replace old history.
        val selectedIntervals = if (activeIntervals.size >= MIN_VALID_INTERVALS) {
            activeIntervals.takeLast(MAX_WINDOW_INTERVALS)
        } else if (activeIntervals.isEmpty()) {
            previousIntervals.takeLast(MAX_WINDOW_INTERVALS)
        } else {
            val needed = MIN_VALID_INTERVALS - activeIntervals.size
            previousIntervals.takeLast(needed) + activeIntervals
        }

        if (selectedIntervals.size < MIN_VALID_INTERVALS) return null

        val averagePerKm = selectedIntervals.average()
        if (!averagePerKm.isFinite() || averagePerKm <= EPSILON) return null

        val range = remainingSocPercent / averagePerKm
        val consumptionPer100Km = averagePerKm * 100.0
        if (!range.isFinite() || range < 0.0 || !consumptionPer100Km.isFinite()) return null

        return Estimate(
            rangeKm = range,
            socPer100Km = consumptionPer100Km,
            distanceWindowKm = selectedIntervals.size * STEP_KM,
            source = Source.MEASURED_1_KM
        )
    }

    @Synchronized
    fun clear() {
        samples.clear()
        pendingRollback = null
    }

    private companion object {
        const val STEP_KM = 1.0
        const val MIN_VALID_INTERVALS = 8
        const val MAX_WINDOW_INTERVALS = 20
        const val EPSILON = 0.0001
        const val SOC_RISE_RESET_PERCENT = 0.2
        const val TELEMETRY_GAP_MILLIS = 3 * 60 * 1000L
        const val MAX_SAMPLE_DISTANCE_KM = 5.0
        const val MAX_SOC_DROP_PERCENT = 20.0
    }
}
