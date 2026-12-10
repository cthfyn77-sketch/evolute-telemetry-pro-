package com.evolute.telemetrypro.data

import kotlin.math.abs

/**
 * Builds consumption observations only when SOC changes by at least one
 * percentage point. After a telemetry gap, the reconnect snapshot is evaluated
 * as one complete interval: a SOC rise invalidates it; a flat or falling SOC
 * keeps the odometer distance and net SOC drop.
 */
object SocConsumptionEngine {
    data class Sample(
        val capturedAtMs: Long,
        val odometerKm: Double,
        val socPercent: Double,
        val online: Boolean,
        val charging: Boolean
    )

    data class Interval(
        val distanceKm: Double,
        val socDropPercent: Double,
        val capturedAtMs: Long,
        val gapBefore: Boolean
    )

    data class Result(
        val intervals: List<Interval>,
        val lastChargeBoundaryAtMs: Long?,
        val excludedIntervalCount: Int
    )

    fun analyze(
        input: List<Sample>,
        maxSampleGapMs: Long = DEFAULT_MAX_SAMPLE_GAP_MS,
        maxNormalPollDistanceKm: Double = MAX_NORMAL_POLL_DISTANCE_KM,
        maxIntervalDistanceKm: Double = MAX_INTERVAL_DISTANCE_KM,
        minimumIntervalDistanceKm: Double = 0.0,
        ignoreElapsedTime: Boolean = false,
        resetBaselineAtMs: Set<Long> = emptySet()
    ): Result {
        val samples = input.asSequence()
            .filter {
                it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 &&
                    it.socPercent.isFinite() && it.socPercent in 0.0..100.0
            }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()

        val intervals = ArrayList<Interval>()
        var baseline: Sample? = null
        var previousTelemetry: Sample? = null
        var invalidSinceBaseline = false
        var chargingSinceBaseline = false
        var odometerRollbackSinceBaseline = false
        var implausibleDistanceSinceBaseline = false
        var pendingGap = false
        var lastChargeBoundaryAtMs: Long? = null
        var excluded = 0

        for (sample in samples) {
            if (sample.capturedAtMs in resetBaselineAtMs) {
                // A new trip starts from the last trusted snapshot before movement.
                // Do not carry the previous trip's SOC/odometer baseline into it.
                baseline = sample
                previousTelemetry = sample
                invalidSinceBaseline = false
                chargingSinceBaseline = sample.charging
                odometerRollbackSinceBaseline = false
                implausibleDistanceSinceBaseline = false
                pendingGap = false
                continue
            }

            if (!sample.online) {
                invalidSinceBaseline = true
                pendingGap = true
                if (sample.charging) {
                    chargingSinceBaseline = true
                    lastChargeBoundaryAtMs = sample.capturedAtMs
                }
                previousTelemetry = sample
                continue
            }

            val previousPoll = previousTelemetry
            if (previousPoll != null) {
                val elapsed = sample.capturedAtMs - previousPoll.capturedAtMs
                val pollDistance = sample.odometerKm - previousPoll.odometerKm
                val reconnectingAfterOffline = !previousPoll.online
                if ((!ignoreElapsedTime && elapsed > maxSampleGapMs) ||
                    (!reconnectingAfterOffline && pollDistance < -EPSILON) ||
                    (!reconnectingAfterOffline && pollDistance > EPSILON &&
                        ((!ignoreElapsedTime && !OdometerDistanceValidator.isPlausible(pollDistance, elapsed)) ||
                            pollDistance > maxIntervalDistanceKm))
                ) {
                    invalidSinceBaseline = true
                    pendingGap = true
                }
                if (!reconnectingAfterOffline && pollDistance < -EPSILON) {
                    odometerRollbackSinceBaseline = true
                }
                if (!reconnectingAfterOffline && pollDistance > EPSILON &&
                    ((!ignoreElapsedTime && !OdometerDistanceValidator.isPlausible(pollDistance, elapsed)) ||
                        pollDistance > maxIntervalDistanceKm)
                ) {
                    implausibleDistanceSinceBaseline = true
                }

                if (previousPoll.charging || sample.charging) {
                    chargingSinceBaseline = true
                    lastChargeBoundaryAtMs = sample.capturedAtMs
                }

                // Cable removal starts a clean baseline but never clears prior measurements.
                if (previousPoll.charging && !sample.charging) {
                    baseline = sample
                    chargingSinceBaseline = false
                    invalidSinceBaseline = false
                    odometerRollbackSinceBaseline = false
                    implausibleDistanceSinceBaseline = false
                    pendingGap = true
                    previousTelemetry = sample
                    continue
                }
            }

            if (sample.charging) {
                chargingSinceBaseline = true
                lastChargeBoundaryAtMs = sample.capturedAtMs
            }

            val previousEvent = baseline
            if (previousEvent == null) {
                baseline = sample
                previousTelemetry = sample
                continue
            }

            if (invalidSinceBaseline) {
                val deltaSoc = sample.socPercent - previousEvent.socPercent
                val deltaKm = sample.odometerKm - previousEvent.odometerKm

                if (deltaSoc > EPSILON) {
                    // A SOC rise across a telemetry gap may hide a charging session.
                    // Exclude the whole gap rather than letting it improve efficiency.
                    excluded++
                } else if (odometerRollbackSinceBaseline || implausibleDistanceSinceBaseline) {
                    // A telemetry gap can be recovered from endpoint SOC/odometer,
                    // but a known rollback or implausible odometer segment cannot.
                    excluded++
                } else if (
                    deltaKm > EPSILON &&
                    deltaKm >= minimumIntervalDistanceKm &&
                    deltaKm <= maxIntervalDistanceKm
                ) {
                    // No SOC rise: retain the full odometer distance and net SOC drop.
                    // A flat SOC produces a zero-drop interval; it contributes distance
                    // but cannot create a km-per-percent efficiency observation.
                    intervals += Interval(
                        distanceKm = deltaKm,
                        socDropPercent = -deltaSoc,
                        capturedAtMs = sample.capturedAtMs,
                        gapBefore = true
                    )
                } else if (deltaKm > EPSILON) {
                    excluded++
                }

                baseline = sample
                invalidSinceBaseline = false
                chargingSinceBaseline = sample.charging
                odometerRollbackSinceBaseline = false
                implausibleDistanceSinceBaseline = false
                // If the reconnect snapshot shows a SOC rise, the entire gap is
                // excluded; preserve the visual break for the next accepted interval.
                pendingGap = deltaSoc > EPSILON
                previousTelemetry = sample
                continue
            }

            val deltaSoc = sample.socPercent - previousEvent.socPercent
            if (abs(deltaSoc) >= MIN_SOC_CHANGE_PERCENT) {
                val distance = sample.odometerKm - previousEvent.odometerKm
                val elapsedFromEvent = sample.capturedAtMs - previousEvent.capturedAtMs
                var waitForMinimumDistance = false
                when {
                    distance < -EPSILON || distance > maxIntervalDistanceKm ||
                        (!ignoreElapsedTime && distance > EPSILON &&
                            !OdometerDistanceValidator.isPlausible(distance, elapsedFromEvent)) -> {
                        excluded++
                        pendingGap = true
                    }
                    deltaSoc > 0.0 -> {
                        // SOC recovery without movement only moves the baseline.
                        // Recovery with movement excludes that entire interval.
                        // Only an explicit charging/cable signal starts a charge window.
                        if (distance > EPSILON) {
                            excluded++
                            pendingGap = true
                        }
                    }
                    distance <= EPSILON -> excluded++ // parked SOC loss is not road consumption
                    chargingSinceBaseline || sample.charging -> {
                        excluded++
                        pendingGap = true
                    }
                    distance < minimumIntervalDistanceKm -> {
                        // Keep the previous SOC/odometer event as the baseline until at least
                        // the required road distance has accumulated.
                        waitForMinimumDistance = true
                    }
                    else -> {
                        intervals += Interval(distance, -deltaSoc, sample.capturedAtMs, pendingGap)
                        pendingGap = false
                    }
                }
                if (!waitForMinimumDistance) {
                    baseline = sample
                    chargingSinceBaseline = sample.charging
                }
            }

            previousTelemetry = sample
        }

        return Result(intervals, lastChargeBoundaryAtMs, excluded)
    }

    private const val MIN_SOC_CHANGE_PERCENT = 1.0
    private const val EPSILON = 0.0001
    private const val DEFAULT_MAX_SAMPLE_GAP_MS = 3 * 60_000L
    private const val MAX_NORMAL_POLL_DISTANCE_KM = 5.0
    private const val MAX_INTERVAL_DISTANCE_KM = 300.0
}
