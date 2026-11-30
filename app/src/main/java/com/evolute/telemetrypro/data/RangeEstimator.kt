package com.evolute.telemetrypro.data

import kotlin.math.abs

/**
 * Estimates driving range from measured SOC consumption at whole-kilometre
 * odometer checkpoints. Up to the latest twenty valid 1-km intervals form the
 * rolling consumption window. No OEM range is returned while data is insufficient.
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
    // A lower odometer reading is held until the next sample confirms that
    // the counter really restarted. This prevents one bad reading from
    // creating a false long-distance interval.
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

        // Offline rows are continuity markers, not measurement points. They
        // also cancel any unconfirmed odometer-reset candidate.
        if (!sample.online || !last.online) {
            pendingRollback = null
            append(sample)
            return
        }

        val pending = pendingRollback
        if (pending != null) {
            if (sample.capturedAtMillis <= pending.capturedAtMillis) return
            when {
                // Consecutive lower readings move the candidate forward until
                // the restarted odometer begins increasing.
                sample.odometerKm < pending.odometerKm - EPSILON -> {
                    pendingRollback = sample
                    return
                }
                // Confirm only while the new counter is still below the old
                // counter and is progressing plausibly from the candidate.
                sample.odometerKm < last.odometerKm - EPSILON &&
                    sample.odometerKm >= pending.odometerKm - EPSILON &&
                    sample.odometerKm - pending.odometerKm <= MAX_SAMPLE_DISTANCE_KM &&
                    sample.socPercent - pending.socPercent >= -MAX_SOC_DROP_PERCENT -> {
                    pendingRollback = null
                    // The confirmation sample is the first trustworthy point
                    // on the restarted odometer. Do not retain the candidate:
                    // it would create a synthetic first kilometre after reset.
                    append(sample)
                    return
                }
                else -> pendingRollback = null // the first rollback was a transient bad reading
            }
        }

        val currentLast = samples.last()
        if (sample.odometerKm < currentLast.odometerKm - EPSILON) {
            pendingRollback = sample
            return
        }

        val elapsed = sample.capturedAtMillis - currentLast.capturedAtMillis
        val distance = sample.odometerKm - currentLast.odometerKm
        // A large distance jump is accepted only after a telemetry outage;
        // estimate() will restart the unfinished interval at this sample.
        if (distance > MAX_SAMPLE_DISTANCE_KM && elapsed <= TELEMETRY_GAP_MILLIS) return
        // A large positive SOC jump can be a real charge completed while
        // the app is closed. Keep it as a reset marker; the estimator
        // will not count consumption across that rise. Large drops remain
        // rejected as implausible telemetry.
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

        // Keep the rolling window of valid 1-km discharge intervals across
        // app launches and charging sessions. Charging samples split the
        // timeline: no interval may cross a plugged-in sample, but valid
        // intervals recorded before charging remain useful historical data.
        if (samples.size < 2) return null

        var baselineDistance = samples.first().odometerKm
        var baselineSoc = samples.first().socPercent
        var nextCheckpoint = baselineDistance + STEP_KM
        val validIntervals = mutableListOf<Double>()
        // Keep one last pre-boundary interval as a temporary bridge until
        // eight complete post-boundary intervals replace it.
        var carriedInterval = false
        var intervalsAfterBoundary = 0

        for (index in 1 until samples.size) {
            val previous = samples[index - 1]
            val current = samples[index]
            val distance = current.odometerKm - previous.odometerKm

            // Offline snapshots are explicit continuity break markers. Do not
            // bridge even a short API outage by interpolating between the
            // surrounding online samples.
            if (!previous.online || !current.online) {
                retainLatestInterval(validIntervals)
                carriedInterval = validIntervals.isNotEmpty()
                intervalsAfterBoundary = 0
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            // Never infer consumption across a charging session. Restart the
            // unfinished interval after unplugging, but retain completed
            // valid intervals from before the charge.
            if (previous.charging || current.charging) {
                retainLatestInterval(validIntervals)
                carriedInterval = validIntervals.isNotEmpty()
                intervalsAfterBoundary = 0
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            // A SOC rise indicates regeneration, a sensor reset, or a charge
            // completed while the app was closed. Treat it as a boundary before
            // considering elapsed time, preserving the latest completed interval.
            if (current.socPercent - previous.socPercent >= SOC_RISE_RESET_PERCENT - EPSILON) {
                retainLatestInterval(validIntervals)
                carriedInterval = validIntervals.isNotEmpty()
                intervalsAfterBoundary = 0
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            // A small positive SOC correction is below the confirmed charge
            // threshold: keep the current kilometre interpolation intact, but
            // discard older consumption history which the correction can skew.
            val socRise = current.socPercent - previous.socPercent
            if (socRise > EPSILON && socRise < SOC_RISE_RESET_PERCENT - EPSILON) {
                validIntervals.clear()
                carriedInterval = false
                intervalsAfterBoundary = 0
            }

            // A prolonged telemetry outage invalidates the old baseline.
            if (current.capturedAtMillis - previous.capturedAtMillis > TELEMETRY_GAP_MILLIS) {
                validIntervals.clear()
                carriedInterval = false
                intervalsAfterBoundary = 0
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }

            if (distance < -EPSILON) {
                validIntervals.clear()
                carriedInterval = false
                intervalsAfterBoundary = 0
                baselineDistance = current.odometerKm
                baselineSoc = current.socPercent
                nextCheckpoint = baselineDistance + STEP_KM
                continue
            }
            if (distance <= EPSILON) continue

            while (nextCheckpoint <= current.odometerKm + EPSILON) {
                if (nextCheckpoint > previous.odometerKm + EPSILON) {
                    val fraction = ((nextCheckpoint - previous.odometerKm) / distance).coerceIn(0.0, 1.0)
                    val checkpointSoc = previous.socPercent +
                        (current.socPercent - previous.socPercent) * fraction
                    val consumed = baselineSoc - checkpointSoc

                    // Invalid intervals are discarded; they are never joined
                    // with a later interval to manufacture a longer sample.
                    if (consumed > EPSILON && consumed.isFinite() &&
                        baselineSoc in 0.0..100.0 && checkpointSoc in 0.0..100.0
                    ) {
                        validIntervals.add(consumed / STEP_KM)
                        if (carriedInterval) {
                            intervalsAfterBoundary++
                            if (intervalsAfterBoundary >= MIN_VALID_INTERVALS) {
                                validIntervals.removeAt(0)
                                carriedInterval = false
                            }
                        }
                        if (validIntervals.size > MAX_WINDOW_INTERVALS) {
                            validIntervals.removeAt(0)
                        }
                    }
                    baselineDistance = nextCheckpoint
                    baselineSoc = checkpointSoc
                }
                nextCheckpoint += STEP_KM
            }
        }

        if (validIntervals.size < MIN_VALID_INTERVALS) return null

        val averagePerKm = validIntervals.average()
        if (!averagePerKm.isFinite() || averagePerKm <= EPSILON) return null

        val range = remainingSocPercent / averagePerKm
        val consumptionPer100Km = averagePerKm * 100.0
        if (!range.isFinite() || range < 0.0 || !consumptionPer100Km.isFinite()) {
            return null
        }

        return Estimate(
            rangeKm = range,
            socPer100Km = consumptionPer100Km,
            distanceWindowKm = validIntervals.size * STEP_KM,
            source = Source.MEASURED_1_KM
        )
    }


    private fun retainLatestInterval(intervals: MutableList<Double>) {
        if (intervals.size > 1) {
            val latest = intervals.last()
            intervals.clear()
            intervals.add(latest)
        }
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
        const val TELEMETRY_GAP_MILLIS = 5 * 60 * 1000L
        const val MAX_SAMPLE_DISTANCE_KM = 5.0
        const val MAX_SOC_DROP_PERCENT = 20.0
    }
}
