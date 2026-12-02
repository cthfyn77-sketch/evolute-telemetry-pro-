package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.ZoneId

/** Battery consumption from the same SOC events and three-value window as range estimation. */
object BatteryConsumptionAnalyzer {
    const val BATTERY_CAPACITY_KWH = 52.0
    const val MAX_SAMPLE_GAP_MS = 3 * 60_000L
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
        val tripReport = TripHistoryAnalyzer.analyze(samples, nowMs, zoneId)\n        val canonicalOdometerIntervals = tripReport.odometerIntervals\n        val history = SocConsumptionEngine.analyze(
            samples.map {
                SocConsumptionEngine.Sample(
                    it.capturedAtMs, it.odometerKm, it.socPercent, it.online, it.charging
                )
            },
            maxSampleGapMs = MAX_SAMPLE_GAP_MS
        )

        val allWindow = SocEfficiencyWindow()
        val todayWindow = SocEfficiencyWindow()
        val sinceChargeWindow = SocEfficiencyWindow()
        val tripWindow = SocEfficiencyWindow()
        val tripPoints = mutableListOf<Point>()
        val sinceChargePoints = mutableListOf<Point>()
        var totalDistance = 0.0
        var todayDistance = 0.0
        var sinceChargeDistance = 0.0
        var tripDistance = 0.0
        var chargeDistance = 0.0

        for (interval in history.intervals) {
            totalDistance += interval.distanceKm
            allWindow.add(interval.distanceKm, interval.socDropPercent)
            if (interval.capturedAtMs in dayStart..nowMs) {
                todayDistance += interval.distanceKm
                todayWindow.add(interval.distanceKm, interval.socDropPercent)
            }

            val inLastChargeCycle = history.lastChargeBoundaryAtMs == null ||
                interval.capturedAtMs >= history.lastChargeBoundaryAtMs
            if (inLastChargeCycle) {
                tripDistance += interval.distanceKm
                val state = tripWindow.add(interval.distanceKm, interval.socDropPercent)
                tripPoints += Point(
                    tripDistance, consumptionFrom(state.kmPerSocPercent),
                    interval.capturedAtMs, interval.gapBefore
                )
            }
            if (history.lastChargeBoundaryAtMs != null &&
                interval.capturedAtMs >= history.lastChargeBoundaryAtMs
            ) {
                sinceChargeDistance += interval.distanceKm
                chargeDistance += interval.distanceKm
                val state = sinceChargeWindow.add(interval.distanceKm, interval.socDropPercent)
                sinceChargePoints += Point(
                    chargeDistance, consumptionFrom(state.kmPerSocPercent),
                    interval.capturedAtMs, interval.gapBefore
                )
            }
        }

        return Report(
            averageKwhPer100Km = consumptionFrom(allWindow.state().kmPerSocPercent),
            todayKwhPer100Km = consumptionFrom(todayWindow.state().kmPerSocPercent),
            sinceChargeKwhPer100Km = if (history.lastChargeBoundaryAtMs != null) {
                consumptionFrom(sinceChargeWindow.state().kmPerSocPercent)
            } else null,
            tripPoints = tripPoints,
            sinceChargePoints = sinceChargePoints,
            totalDistanceKm = totalDistance,
            todayDistanceKm = todayDistance,
            sinceChargeDistanceKm = history.lastChargeBoundaryAtMs?.let { sinceChargeDistance }
        )
    }

    private fun consumptionFrom(kmPerSocPercent: Double): Double =
        BATTERY_CAPACITY_KWH / kmPerSocPercent
}
