package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.ZoneId

/**
 * Energy consumption derived from the shared rolling eight-observation SOC
 * efficiency model. Graph points represent real endpoint-to-endpoint SOC
 * changes; telemetry gaps remain one aggregate observation.
 */
object BatteryConsumptionAnalyzer {
    const val BATTERY_CAPACITY_KWH = 52.0
    const val MAX_SAMPLE_GAP_MS = 3 * 60_000L
    private const val NORMAL_SAMPLE_DISTANCE_KM = 5.0
    private const val MAX_INTERVAL_DISTANCE_KM = 300.0
    private const val MAX_NORMAL_SOC_DROP_PERCENT = 12.0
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
        val socDropPercent: Double,
        val capturedAtMs: Long,
        val recoveredGap: Boolean = false
    )

    private data class BuiltHistory(
        val segments: List<Segment>,
        val lastChargeBoundaryAtMs: Long?
    )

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
        val latest = samples.lastOrNull()
        val initialRate = latest?.let { sample ->
            val stock = sample.stockRangeKm?.takeIf { it.isFinite() && it >= 0.0 }
            if (stock != null && sample.socPercent > EPSILON) stock / sample.socPercent else null
        }

        val allWindow = SocEfficiencyWindow(initialRate)
        val todayWindow = SocEfficiencyWindow(initialRate)
        val sinceChargeWindow = SocEfficiencyWindow(initialRate)
        val tripWindow = SocEfficiencyWindow(initialRate)
        val tripPoints = mutableListOf<Point>()
        val chargePoints = mutableListOf<Point>()

        var totalDistance = 0.0
        var todayDistance = 0.0
        var sinceChargeDistance = 0.0
        var tripDistance = 0.0
        var chargeDistance = 0.0
        var hasSinceChargeSegments = false

        for (segment in built.segments) {
            totalDistance += segment.distanceKm
            val allState = allWindow.add(segment.distanceKm, segment.socDropPercent)

            if (segment.capturedAtMs in dayStart..nowMs) {
                todayDistance += segment.distanceKm
                todayWindow.add(segment.distanceKm, segment.socDropPercent)
            }

            if (built.lastChargeBoundaryAtMs != null &&
                segment.capturedAtMs >= built.lastChargeBoundaryAtMs
            ) {
                hasSinceChargeSegments = true
                sinceChargeDistance += segment.distanceKm
                chargeDistance += segment.distanceKm
                val chargeState = sinceChargeWindow.add(segment.distanceKm, segment.socDropPercent)
                chargePoints += Point(
                    distanceKm = chargeDistance,
                    consumptionKwhPer100Km = consumptionFrom(chargeState.kmPerSocPercent) ?: 0.0,
                    capturedAtMs = segment.capturedAtMs,
                    gapBefore = segment.recoveredGap
                )
            }

            if (built.lastChargeBoundaryAtMs == null ||
                segment.capturedAtMs >= built.lastChargeBoundaryAtMs
            ) {
                tripDistance += segment.distanceKm
                val tripState = tripWindow.add(segment.distanceKm, segment.socDropPercent)
                tripPoints += Point(
                    distanceKm = tripDistance,
                    consumptionKwhPer100Km = consumptionFrom(tripState.kmPerSocPercent) ?: 0.0,
                    capturedAtMs = segment.capturedAtMs,
                    gapBefore = segment.recoveredGap
                )
            }
        }

        return Report(
            averageKwhPer100Km = consumptionFrom(allWindow.state().kmPerSocPercent),
            todayKwhPer100Km = consumptionFrom(todayWindow.state().kmPerSocPercent),
            sinceChargeKwhPer100Km = if (built.lastChargeBoundaryAtMs != null) {
                consumptionFrom(sinceChargeWindow.state().kmPerSocPercent)
            } else null,
            tripPoints = tripPoints,
            sinceChargePoints = chargePoints,
            totalDistanceKm = totalDistance,
            todayDistanceKm = todayDistance,
            sinceChargeDistanceKm = built.lastChargeBoundaryAtMs?.let {
                if (hasSinceChargeSegments) sinceChargeDistance else 0.0
            }
        )
    }

    private fun consumptionFrom(kmPerSocPercent: Double?): Double? =
        kmPerSocPercent?.takeIf { it.isFinite() && it > EPSILON }
            ?.let { BATTERY_CAPACITY_KWH / it }

    /**
     * Keep each actual telemetry interval as one observation. For an outage,
     * compare the last online sample before it with the first online sample
     * after it; never manufacture intermediate kilometre checkpoints.
     */
    private fun buildSegments(samples: List<TripHistorySample>): BuiltHistory {
        val segments = ArrayList<Segment>()
        var previousOnline: TripHistorySample? = null
        var sawOffline = false
        var sawChargingDuringGap = false
        var lastChargeBoundaryAtMs: Long? = null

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
            val elapsed = sample.capturedAtMs - previous.capturedAtMs
            val timeGap = sawOffline || elapsed > MAX_SAMPLE_GAP_MS
            val chargingAcrossInterval = sample.charging || previous.charging || sawChargingDuringGap
            sawOffline = false
            sawChargingDuringGap = false

            if (chargingAcrossInterval) {
                lastChargeBoundaryAtMs = sample.capturedAtMs
                previousOnline = sample
                continue
            }

            if (distance < -EPSILON) {
                // Reset the baseline after an odometer rollback.
                previousOnline = sample
                continue
            }

            if (distance <= EPSILON) {
                if (socDrop < -EPSILON) lastChargeBoundaryAtMs = sample.capturedAtMs
                previousOnline = sample
                continue
            }

            // Ignore implausible jumps during normal polling without advancing
            // the trusted baseline. Long gaps may legitimately aggregate them.
            if (distance > NORMAL_SAMPLE_DISTANCE_KM && !timeGap) continue
            if (distance > MAX_INTERVAL_DISTANCE_KM) {
                previousOnline = sample
                continue
            }

            val isGap = timeGap || distance > NORMAL_SAMPLE_DISTANCE_KM
            if (socDrop <= EPSILON ||
                (!isGap && socDrop > MAX_NORMAL_SOC_DROP_PERCENT) ||
                (isGap && socDrop > 100.0)
            ) {
                previousOnline = sample
                continue
            }

            segments += Segment(
                distanceKm = distance,
                socDropPercent = socDrop,
                capturedAtMs = sample.capturedAtMs,
                recoveredGap = isGap
            )
            previousOnline = sample
        }

        return BuiltHistory(segments, lastChargeBoundaryAtMs)
    }
}
