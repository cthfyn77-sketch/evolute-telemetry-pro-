package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Energy consumption calculated from the same kilometre-checkpoint and
 * telemetry-gap rules as RangeEstimator. The range estimator itself remains
 * unchanged; this analyzer keeps full-period totals rather than a rolling
 * range window.
 */
object BatteryConsumptionAnalyzer {
    const val BATTERY_CAPACITY_KWH = 52.0
    const val MAX_SAMPLE_GAP_MS = 3 * 60_000L
    private const val STEP_KM = 1.0
    private const val MAX_SAMPLE_DISTANCE_KM = 5.0
    private const val MAX_NORMAL_SOC_CHANGE_PERCENT = 20.0
    private const val EPSILON = 0.0001
    private val MOSCOW = ZoneId.of("Europe/Moscow")

    data class Point(
        val distanceKm: Double,
        val consumptionKwhPer100Km: Double,
        val capturedAtMs: Long,
        val gapBefore: Boolean = false
    )

    data class Report(
        val averageKwhPer100Km: Double?,
        val todayKwhPer100Km: Double?,
        val sinceChargeKwhPer100Km: Double?,
        val tripPoints: List<Point>,
        val sinceChargePoints: List<Point>,
        val totalDistanceKm: Double,
        val todayDistanceKm: Double,
        val sinceChargeDistanceKm: Double?
    )

    private data class Segment(
        val distanceKm: Double,
        val socUsedPercent: Double,
        val capturedAtMs: Long,
        val recoveredGap: Boolean = false
    )

    private data class BuiltHistory(
        val segments: List<Segment>,
        val lastChargeBoundaryAtMs: Long?
    )

    private data class Totals(var distance: Double = 0.0, var socUsed: Double = 0.0) {
        fun add(segment: Segment) {
            distance += segment.distanceKm
            socUsed += segment.socUsedPercent
        }

        fun consumption(): Double? =
            if (distance > EPSILON && socUsed > EPSILON) {
                socUsed * BATTERY_CAPACITY_KWH / distance
            } else null
    }

    fun analyze(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = MOSCOW
    ): Report {
        val samples = input.asSequence()
            .filter {
                it.capturedAtMs > 0L && it.odometerKm.isFinite() && it.odometerKm >= 0.0 &&
                    it.socPercent.isFinite() && it.socPercent in 0.0..100.0
            }
            .sortedBy { it.capturedAtMs }
            .distinctBy { it.capturedAtMs }
            .toList()

        val dayStart = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            .atStartOfDay(zoneId).toInstant().toEpochMilli()
        val built = buildSegments(samples)
        val all = Totals()
        val today = Totals()
        val sinceCharge = Totals()
        val tripPoints = mutableListOf<Point>()
        val chargePoints = mutableListOf<Point>()

        var tripDistance = 0.0
        var tripSocUsed = 0.0
        var chargeDistance = 0.0
        var chargeSocUsed = 0.0

        for (segment in built.segments) {
            all.add(segment)
            if (segment.capturedAtMs in dayStart..nowMs) today.add(segment)

            if (built.lastChargeBoundaryAtMs != null &&
                segment.capturedAtMs >= built.lastChargeBoundaryAtMs
            ) {
                sinceCharge.add(segment)
                chargeDistance += segment.distanceKm
                chargeSocUsed += segment.socUsedPercent
                val chargeAverage = if (chargeDistance > EPSILON) {
                    (chargeSocUsed * BATTERY_CAPACITY_KWH / chargeDistance).coerceAtLeast(0.0)
                } else 0.0
                chargePoints += Point(
                    distanceKm = chargeDistance,
                    consumptionKwhPer100Km = chargeAverage,
                    capturedAtMs = segment.capturedAtMs,
                    gapBefore = segment.recoveredGap
                )
            }

            // The trip chart starts afresh after the latest charge boundary,
            // while the overall and daily totals above retain earlier driving.
            if (built.lastChargeBoundaryAtMs == null ||
                segment.capturedAtMs >= built.lastChargeBoundaryAtMs
            ) {
                tripDistance += segment.distanceKm
                tripSocUsed += segment.socUsedPercent
                val tripAverage = if (tripDistance > EPSILON) {
                    (tripSocUsed * BATTERY_CAPACITY_KWH / tripDistance).coerceAtLeast(0.0)
                } else 0.0
                tripPoints += Point(
                    distanceKm = tripDistance,
                    consumptionKwhPer100Km = tripAverage,
                    capturedAtMs = segment.capturedAtMs,
                    gapBefore = segment.recoveredGap
                )
            }
        }

        return Report(
            averageKwhPer100Km = all.consumption(),
            todayKwhPer100Km = today.consumption(),
            sinceChargeKwhPer100Km = sinceCharge.consumption(),
            tripPoints = tripPoints,
            sinceChargePoints = chargePoints,
            totalDistanceKm = all.distance,
            todayDistanceKm = today.distance,
            sinceChargeDistanceKm = built.lastChargeBoundaryAtMs?.let { sinceCharge.distance }
        )
    }

    /**
     * Normal telemetry is interpolated at every full odometer kilometre.
     * A genuine outage is retained as one aggregate segment using the last
     * trustworthy online sample on each side; it is not expanded into fake
     * kilometres, so distance and energy totals remain conserved.
     */
    private fun buildSegments(samples: List<TripHistorySample>): BuiltHistory {
        val segments = ArrayList<Segment>()
        var lastOnline: TripHistorySample? = null
        var sawOffline = false
        var baselineDistance = 0.0
        var baselineSoc = 0.0
        var nextCheckpoint = 0.0
        var hasBaseline = false
        var pendingRollback: TripHistorySample? = null
        var lastChargeBoundaryAtMs: Long? = null

        fun resetBaseline(sample: TripHistorySample) {
            baselineDistance = sample.odometerKm
            baselineSoc = sample.socPercent
            nextCheckpoint = baselineDistance + STEP_KM
            hasBaseline = true
        }

        for (sample in samples) {
            if (!sample.online) {
                pendingRollback = null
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

            val pending = pendingRollback
            if (pending != null) {
                when {
                    sample.odometerKm < pending.odometerKm - EPSILON -> {
                        pendingRollback = sample
                        continue
                    }
                    sample.odometerKm < previous.odometerKm - EPSILON &&
                        sample.odometerKm >= pending.odometerKm - EPSILON &&
                        sample.odometerKm - pending.odometerKm <= MAX_SAMPLE_DISTANCE_KM &&
                        sample.socPercent - pending.socPercent >= -MAX_NORMAL_SOC_CHANGE_PERCENT -> {
                        // Confirmed odometer reset: establish a new baseline,
                        // but do not count the reset itself as driving.
                        pendingRollback = null
                        lastOnline = sample
                        resetBaseline(sample)
                        sawOffline = false
                        continue
                    }
                    else -> pendingRollback = null
                }
            }

            val distance = sample.odometerKm - previous.odometerKm
            val elapsed = sample.capturedAtMs - previous.capturedAtMs
            val socChange = sample.socPercent - previous.socPercent

            val stationaryCharge = distance <= EPSILON && socChange > EPSILON
            if (sample.charging || previous.charging || stationaryCharge) {
                pendingRollback = null
                lastChargeBoundaryAtMs = sample.capturedAtMs
                lastOnline = sample
                resetBaseline(sample)
                sawOffline = false
                continue
            }

            if (distance < -EPSILON) {
                // Wait for the next online sample to distinguish a real reset
                // from a one-off odometer glitch, matching RangeEstimator.
                pendingRollback = sample
                continue
            }

            // Match RangeEstimator.add(): a jump beyond 5 km within
            // the normal 3-minute telemetry window is a bad odometer sample,
            // not an outage. Ignore it without advancing the trusted baseline.
            if (distance > MAX_SAMPLE_DISTANCE_KM && elapsed <= MAX_SAMPLE_GAP_MS) {
                continue
            }

            val isGap = sawOffline || elapsed > MAX_SAMPLE_GAP_MS ||
                distance > MAX_SAMPLE_DISTANCE_KM
            if (isGap) {
                if (distance > EPSILON) {
                    val aggregateSocUsed = previous.socPercent - sample.socPercent
                    if (aggregateSocUsed.isFinite()) {
                        segments += Segment(
                            distanceKm = distance,
                            socUsedPercent = aggregateSocUsed,
                            capturedAtMs = sample.capturedAtMs,
                            recoveredGap = true
                        )
                    }
                }
                lastOnline = sample
                resetBaseline(sample)
                sawOffline = false
                continue
            }

            if (distance <= EPSILON) {
                // Parked SOC loss is not driving consumption; rebase to avoid
                // attributing standby drain to the next kilometre.
                if (socChange < -EPSILON) resetBaseline(sample)
                lastOnline = sample
                continue
            }

            // Match RangeEstimator: large SOC jumps are tolerated only across
            // a real gap. During continuous telemetry they are treated as bad data.
            if (abs(socChange) > MAX_NORMAL_SOC_CHANGE_PERCENT) continue
            if (!hasBaseline) resetBaseline(previous)

            while (nextCheckpoint <= sample.odometerKm + EPSILON) {
                if (nextCheckpoint > previous.odometerKm + EPSILON) {
                    val fraction = ((nextCheckpoint - previous.odometerKm) / distance)
                        .coerceIn(0.0, 1.0)
                    val checkpointSoc = previous.socPercent + socChange * fraction
                    val consumed = baselineSoc - checkpointSoc
                    if (consumed.isFinite() && baselineSoc in 0.0..100.0 &&
                        checkpointSoc in 0.0..100.0
                    ) {
                        val checkpointAt = previous.capturedAtMs +
                            ((sample.capturedAtMs - previous.capturedAtMs) * fraction).toLong()
                        segments += Segment(
                            distanceKm = STEP_KM,
                            socUsedPercent = consumed,
                            capturedAtMs = checkpointAt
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

        return BuiltHistory(segments, lastChargeBoundaryAtMs)
    }
}
