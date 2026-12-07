package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.ZoneId

/** Battery consumption from the shared SOC events; road distance comes from TripHistoryAnalyzer. */
object BatteryConsumptionAnalyzer {
    const val BATTERY_CAPACITY_KWH = 52.0
    private val MOSCOW = ZoneId.of("Europe/Moscow")

    data class Point(
        val distanceKm: Double,
        val consumptionKwhPer100Km: Double,
        val capturedAtMs: Long,
        val gapBefore: Boolean = false,
        /** True while the plotted value is an initial/held estimate rather than a fully measured window. */
        val estimated: Boolean = false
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
        /** Same rolling consumption series used by trip history and completed-trip summaries. */
        val historyPoints: List<Point> = emptyList(),
        /** Only the currently open trip; starts with a dashed initial estimate and updates with telemetry. */
        val currentTripPoints: List<Point> = emptyList()
    )

    fun analyze(
        input: List<TripHistorySample>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = MOSCOW,
        tripReportOverride: TripHistoryAnalyzer.Report? = null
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
        val tripReport = tripReportOverride ?: TripHistoryAnalyzer.analyze(samples, nowMs, zoneId)
        val canonicalIntervals = tripReport.odometerIntervals
        val history = SocConsumptionEngine.analyze(
            samples.map {
                SocConsumptionEngine.Sample(
                    it.capturedAtMs, it.odometerKm, it.socPercent, it.online, it.charging
                )
            },
            minimumIntervalDistanceKm = 1.0,
            ignoreElapsedTime = true,
            resetBaselineAtMs = tripReport.trips.map { it.startedAtMs }.toSet()
        )
        val lastChargeBoundaryAtMs = history.lastChargeBoundaryAtMs
        val allWindow = SocEfficiencyWindow(seedWithDefault = false)
        val todayWindow = SocEfficiencyWindow(seedWithDefault = false)
        val sinceChargeWindow = SocEfficiencyWindow(seedWithDefault = false)
        val tripWindow = SocEfficiencyWindow(seedWithDefault = false)
        val currentTripWindow = SocEfficiencyWindow(seedWithDefault = false)
        val tripPoints = mutableListOf<Point>()
        val sinceChargePoints = mutableListOf<Point>()
        val historyPoints = mutableListOf<Point>()
        val currentTripPoints = mutableListOf<Point>()
        val historyWindow = SocEfficiencyWindow(seedWithDefault = false)
        var historyTripStartAtMs: Long? = null
        var historyTripInitialized = false
        // Keep the latest completed trip on screen until a new trip is detected.
        val currentTrip = tripReport.trips.firstOrNull { !it.completed }
            ?: tripReport.trips.firstOrNull()
        val currentTripStartAtMs = currentTrip?.startedAtMs
        if (currentTripStartAtMs != null) {
            currentTripPoints += Point(
                distanceKm = 0.0,
                consumptionKwhPer100Km = consumptionFrom(SocEfficiencyWindow.DEFAULT_KM_PER_SOC_PERCENT),
                capturedAtMs = currentTripStartAtMs,
                estimated = true
            )
        }

        fun canonicalDistanceAt(atMs: Long, sinceMs: Long? = null): Double =
            canonicalIntervals.asSequence()
                .filter { it.toAtMs <= atMs && (sinceMs == null || it.fromAtMs >= sinceMs) }
                .sumOf { it.distanceKm }

        for (interval in history.intervals) {
            allWindow.add(interval.distanceKm, interval.socDropPercent)
            val intervalTripStartAtMs = tripReport.trips.firstOrNull {
                interval.capturedAtMs in it.startedAtMs..it.endedAtMs
            }?.startedAtMs
            if (!historyTripInitialized || intervalTripStartAtMs != historyTripStartAtMs) {
                historyWindow.reset()
                historyTripStartAtMs = intervalTripStartAtMs
                historyTripInitialized = true
            }
            val historyState = historyWindow.add(interval.distanceKm, interval.socDropPercent)
            historyPoints += Point(
                canonicalDistanceAt(interval.capturedAtMs),
                consumptionFrom(historyState.kmPerSocPercent),
                interval.capturedAtMs,
                interval.gapBefore
            )
            if (interval.capturedAtMs in dayStart..nowMs) {
                todayWindow.add(interval.distanceKm, interval.socDropPercent)
            }

            if (currentTrip != null &&
                interval.capturedAtMs in currentTrip.startedAtMs..currentTrip.endedAtMs
            ) {
                if (interval.gapBefore) currentTripWindow.reset()
                val state = currentTripWindow.add(interval.distanceKm, interval.socDropPercent)
                currentTripPoints += Point(
                    distanceKm = canonicalDistanceAt(interval.capturedAtMs, currentTripStartAtMs),
                    consumptionKwhPer100Km = consumptionFrom(state.kmPerSocPercent),
                    capturedAtMs = interval.capturedAtMs,
                    gapBefore = interval.gapBefore,
                    estimated = state.usesInitialBaseline
                )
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
        // Extend the last known value to the live odometer position as a dashed estimate.
        // This keeps the current-trip chart visible before the first SOC drop and between observations.
        val currentTripLastPoint = currentTripPoints.lastOrNull()
        if (currentTrip != null && currentTripLastPoint != null &&
            currentTrip.distanceKm > currentTripLastPoint.distanceKm + 0.0001
        ) {
            currentTripPoints += Point(
                distanceKm = currentTrip.distanceKm,
                consumptionKwhPer100Km = currentTripLastPoint.consumptionKwhPer100Km,
                capturedAtMs = currentTrip.endedAtMs,
                estimated = true
            )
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
            historyPoints = historyPoints,
            currentTripPoints = currentTripPoints
        )
    }

    private fun consumptionFrom(kmPerSocPercent: Double): Double =
        BATTERY_CAPACITY_KWH / kmPerSocPercent
}
