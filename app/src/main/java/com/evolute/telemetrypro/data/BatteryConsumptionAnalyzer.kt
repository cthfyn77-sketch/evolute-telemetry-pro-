package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.ZoneId

/** Battery consumption from the shared SOC events; road distance comes from TripHistoryAnalyzer. */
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
        val sinceChargeDistanceKm: Double?,
        /** Same rolling consumption series used by the Battery tab graph, across all retained history. */
        val historyPoints: List<Point> = emptyList()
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
        val tripReport = TripHistoryAnalyzer.analyze(samples, nowMs, zoneId)
        val canonicalIntervals = tripReport.odometerIntervals
        val history = SocConsumptionEngine.analyze(
            samples.map {
                SocConsumptionEngine.Sample(
                    it.capturedAtMs, it.odometerKm, it.socPercent, it.online, it.charging
                )
            },
            maxSampleGapMs = MAX_SAMPLE_GAP_MS
        )
        val lastChargeBoundaryAtMs = history.lastChargeBoundaryAtMs
        val allWindow = SocEfficiencyWindow()
        val todayWindow = SocEfficiencyWindow()
        val sinceChargeWindow = SocEfficiencyWindow()
        val tripWindow = SocEfficiencyWindow()
        val tripPoints = mutableListOf<Point>()
        val sinceChargePoints = mutableListOf<Point>()
        val historyPoints = mutableListOf<Point>()

        fun canonicalDistanceAt(atMs: Long, sinceMs: Long? = null): Double =
            canonicalIntervals.asSequence()
                .filter { it.toAtMs <= atMs && (sinceMs == null || it.fromAtMs >= sinceMs) }
                .sumOf { it.distanceKm }

        for (interval in history.intervals) {
            allWindow.add(interval.distanceKm, interval.socDropPercent)
            val allState = allWindow.state()
            historyPoints += Point(
                canonicalDistanceAt(interval.capturedAtMs),
                consumptionFrom(allState.kmPerSocPercent),
                interval.capturedAtMs,
                interval.gapBefore
            )
            if (interval.capturedAtMs in dayStart..nowMs) {
                todayWindow.add(interval.distanceKm, interval.socDropPercent)
            }

            val inLastChargeCycle = lastChargeBoundaryAtMs == null ||
                interval.capturedAtMs >= lastChargeBoundaryAtMs
            if (inLastChargeCycle) {
                val state = tripWindow.add(interval.distanceKm, interval.socDropPercent)
                tripPoints += Point(
                    canonicalDistanceAt(interval.capturedAtMs, lastChargeBoundaryAtMs),
                    consumptionFrom(state.kmPerSocPercent),
                    interval.capturedAtMs,
                    interval.gapBefore
                )
            }
            if (lastChargeBoundaryAtMs != null &&
                interval.capturedAtMs >= lastChargeBoundaryAtMs
            ) {
                val state = sinceChargeWindow.add(interval.distanceKm, interval.socDropPercent)
                sinceChargePoints += Point(
                    canonicalDistanceAt(interval.capturedAtMs, lastChargeBoundaryAtMs),
                    consumptionFrom(state.kmPerSocPercent),
                    interval.capturedAtMs,
                    interval.gapBefore
                )
            }
        }

        return Report(
            averageKwhPer100Km = consumptionFrom(allWindow.state().kmPerSocPercent),
            todayKwhPer100Km = consumptionFrom(todayWindow.state().kmPerSocPercent),
            sinceChargeKwhPer100Km = if (lastChargeBoundaryAtMs != null) {
                consumptionFrom(sinceChargeWindow.state().kmPerSocPercent)
            } else null,
            tripPoints = tripPoints,
            sinceChargePoints = sinceChargePoints,
            totalDistanceKm = canonicalIntervals.sumOf { it.distanceKm },
            todayDistanceKm = tripReport.distanceTodayKm,
            sinceChargeDistanceKm = tripReport.distanceSinceLastChargeKm,
            historyPoints = historyPoints
        )
    }

    private fun consumptionFrom(kmPerSocPercent: Double): Double =
        BATTERY_CAPACITY_KWH / kmPerSocPercent
}
