package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.ZoneId

/** Battery consumption from measured SOC-change events; road distance comes from TripHistoryAnalyzer. */
object BatteryConsumptionAnalyzer {
    const val BATTERY_CAPACITY_KWH = 52.0
    /** Core fallback before enough accepted SOC-distance evidence exists. */
    const val CORE_BASELINE_KM_PER_SOC_PERCENT = 3.5
    private val MOSCOW = ZoneId.of("Europe/Moscow")

    data class Point(
        val distanceKm: Double,
        val consumptionKwhPer100Km: Double,
        val capturedAtMs: Long,
        val gapBefore: Boolean = false,
        /** True while fewer than three measured SOC changes are in the rolling window, or value is held. */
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
        val historyPoints: List<Point> = emptyList(),
        val currentTripPoints: List<Point> = emptyList()
    )

    /** Filter a Core-owned series for the selected history window. */
    fun sinceChargePoints(
        report: Report,
        periodMs: Long?,
        nowMs: Long = System.currentTimeMillis()
    ): List<Point> {
        val cutoffAtMs = periodMs?.let { nowMs - it } ?: Long.MIN_VALUE
        return report.sinceChargePoints.filter { it.capturedAtMs >= cutoffAtMs }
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
        val tripReport = TripHistoryAnalyzer.analyze(samples, nowMs, zoneId)
        val canonicalIntervals = tripReport.odometerIntervals
        val history = SocConsumptionEngine.analyze(
            samples.map {
                SocConsumptionEngine.Sample(
                    it.capturedAtMs, it.odometerKm, it.socPercent, it.online, it.charging
                )
            },
            minimumIntervalDistanceKm = 0.0,
            ignoreElapsedTime = true,
            resetBaselineAtMs = tripReport.trips.map { it.startedAtMs }.toSet()
        )
        val lastChargeBoundaryAtMs = history.lastChargeBoundaryAtMs
        val allWindow = SocEfficiencyWindow()
        val todayWindow = SocEfficiencyWindow()
        val sinceChargeWindow = SocEfficiencyWindow()
        val tripWindow = SocEfficiencyWindow()
        val currentTripWindow = SocEfficiencyWindow()
        val tripPoints = mutableListOf<Point>()
        val sinceChargePoints = mutableListOf<Point>()
        val historyPoints = mutableListOf<Point>()
        val currentTripPoints = mutableListOf<Point>()
        val historyWindow = SocEfficiencyWindow()
        var historyTripStartAtMs: Long? = null
        var historyTripInitialized = false
        // Keep the latest completed trip on screen until a new trip is detected.
        val currentTrip = tripReport.trips.firstOrNull { !it.completed }
            ?: tripReport.trips.firstOrNull()
        val currentTripStartAtMs = currentTrip?.startedAtMs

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
            historyState.kmPerSocPercent?.let { rate ->
                historyPoints += Point(
                    canonicalDistanceAt(interval.capturedAtMs),
                    consumptionFrom(rate),
                    interval.capturedAtMs,
                    interval.gapBefore,
                    estimated = historyState.measuredObservations < SocEfficiencyWindow.WINDOW_SIZE
                )
            }

            if (interval.capturedAtMs in dayStart..nowMs) {
                todayWindow.add(interval.distanceKm, interval.socDropPercent)
            }

            if (currentTrip != null &&
                interval.capturedAtMs in currentTrip.startedAtMs..currentTrip.endedAtMs
            ) {
                if (interval.gapBefore) currentTripWindow.reset()
                val state = currentTripWindow.add(interval.distanceKm, interval.socDropPercent)
                state.kmPerSocPercent?.let { rate ->
                    currentTripPoints += Point(
                        distanceKm = canonicalDistanceAt(interval.capturedAtMs, currentTripStartAtMs),
                        consumptionKwhPer100Km = consumptionFrom(rate),
                        capturedAtMs = interval.capturedAtMs,
                        gapBefore = interval.gapBefore,
                        estimated = state.measuredObservations < SocEfficiencyWindow.WINDOW_SIZE
                    )
                }
            }

            val inLastChargeCycle = lastChargeBoundaryAtMs == null ||
                interval.capturedAtMs >= lastChargeBoundaryAtMs
            if (inLastChargeCycle) {
                val state = tripWindow.add(interval.distanceKm, interval.socDropPercent)
                state.kmPerSocPercent?.let { rate ->
                    tripPoints += Point(
                        canonicalDistanceAt(interval.capturedAtMs, lastChargeBoundaryAtMs),
                        consumptionFrom(rate),
                        interval.capturedAtMs,
                        interval.gapBefore,
                        estimated = state.measuredObservations < SocEfficiencyWindow.WINDOW_SIZE
                    )
                }
            }
            if (lastChargeBoundaryAtMs != null &&
                interval.capturedAtMs >= lastChargeBoundaryAtMs
            ) {
                val state = sinceChargeWindow.add(interval.distanceKm, interval.socDropPercent)
                state.kmPerSocPercent?.let { rate ->
                    sinceChargePoints += Point(
                        canonicalDistanceAt(interval.capturedAtMs, lastChargeBoundaryAtMs),
                        consumptionFrom(rate),
                        interval.capturedAtMs,
                        interval.gapBefore,
                        estimated = state.measuredObservations < SocEfficiencyWindow.WINDOW_SIZE
                    )
                }
            }
        }

        // The trip chart's final value must match the canonical whole-trip metric used
        // by trip history. A simple mean of per-interval km/% ratios can bias the
        // rolling window when SOC deltas differ in size (for example 1% and 3%).
        val canonicalTripConsumption = currentTrip?.let {
            HomeConsumptionAnalyzer.measuredConsumptionKwhPer100Km(it)
        }
        if (currentTrip != null && canonicalTripConsumption != null &&
            currentTrip.distanceKm.isFinite() && currentTrip.distanceKm > 0.0
        ) {
            val finalPoint = Point(
                distanceKm = currentTrip.distanceKm,
                consumptionKwhPer100Km = canonicalTripConsumption,
                capturedAtMs = currentTrip.endedAtMs,
                // A whole-trip weighted value is considered established after at least
                // two independent SOC-change observations; a single interval remains provisional.
                estimated = currentTrip.efficiencyIntervalCount < 2
            )
            if (currentTripPoints.isNotEmpty() &&
                kotlin.math.abs(currentTripPoints.last().distanceKm - finalPoint.distanceKm) <= 0.0001
            ) {
                currentTripPoints[currentTripPoints.lastIndex] = finalPoint
            } else {
                currentTripPoints += finalPoint
            }
        } else {
            // If the trip has no canonical SOC measurement yet, keep the last
            // measured point as a dashed hold at the current odometer position.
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
        }

        // Every trip chart starts at trip-relative 0 km. Until the first accepted
        // SOC-distance observation, use the Core fallback of 3.5 km per 1% SOC
        // (52 kWh / 3.5 = 14.86 kWh/100 km) and mark it as estimated.
        // If no SOC event exists yet, extend that fallback to the current odometer
        // distance so the graph still represents the whole trip rather than vanishing.
        if (currentTrip != null) {
            val baselineConsumption = consumptionFrom(CORE_BASELINE_KM_PER_SOC_PERCENT)
            val firstPoint = currentTripPoints.firstOrNull()
            currentTripPoints.add(
                0,
                Point(
                    distanceKm = 0.0,
                    consumptionKwhPer100Km = baselineConsumption,
                    capturedAtMs = currentTrip.startedAtMs,
                    estimated = true
                )
            )
            if (currentTripPoints.size == 1 && currentTrip.distanceKm > 0.0001) {
                currentTripPoints += Point(
                    distanceKm = currentTrip.distanceKm,
                    consumptionKwhPer100Km = baselineConsumption,
                    capturedAtMs = currentTrip.endedAtMs,
                    estimated = true
                )
            }
        }

        return Report(
            averageKwhPer100Km = consumptionFromOrNull(allWindow.state().kmPerSocPercent),
            todayKwhPer100Km = consumptionFromOrNull(todayWindow.state().kmPerSocPercent),
            sinceChargeKwhPer100Km = if (lastChargeBoundaryAtMs != null) {
                consumptionFromOrNull(sinceChargeWindow.state().kmPerSocPercent)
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

    private fun consumptionFromOrNull(kmPerSocPercent: Double?): Double? =
        kmPerSocPercent?.takeIf { it.isFinite() && it > 0.0001 }?.let(::consumptionFrom)
}
