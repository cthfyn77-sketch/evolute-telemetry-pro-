package com.evolute.telemetrypro.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Joins completed trips to the actual kWh/100 km point series plotted on the Battery tab. */
object TripConsumptionAnalyzer {
    data class TripSummary(
        val trip: TripHistoryAnalyzer.Trip,
        val averageConsumptionKwhPer100Km: Double?,
        val chartPoints: List<TripHistoryAnalyzer.TripChartPoint>
    )

    data class DailySummary(
        val date: LocalDate,
        val tripCount: Int,
        val totalDistanceKm: Double,
        val averageConsumptionKwhPer100Km: Double?,
        val averageSpeedKmh: Double?
    ) {
        val averageDistanceKm: Double
            get() = if (tripCount > 0) totalDistanceKm / tripCount else 0.0
    }

    data class Report(
        val completedTrips: List<TripSummary>,
        val dailySummaries: List<DailySummary>
    )

    fun analyze(
        tripReport: TripHistoryAnalyzer.Report,
        batteryGraphPoints: List<BatteryConsumptionAnalyzer.Point>,
        zoneId: ZoneId = ZoneId.of("Europe/Moscow")
    ): Report {
        val validGraphPoints = batteryGraphPoints.filter {
            it.capturedAtMs > 0L && it.consumptionKwhPer100Km.isFinite() &&
                it.consumptionKwhPer100Km >= 0.0
        }
        val summaries = tripReport.completedTrips.map { trip ->
            val tripGraphPoints = validGraphPoints.filter {
                it.capturedAtMs in trip.startedAtMs..trip.endedAtMs
            }
            val consumptionByTime = linkedMapOf<Long, Double?>()
            val consumptionBreaks = mutableSetOf<Long>()
            var previousConsumptionAtMs: Long? = null
            tripGraphPoints.sortedBy { it.capturedAtMs }.forEach { point ->
                val previousAt = previousConsumptionAtMs
                if (point.gapBefore && previousAt != null && point.capturedAtMs > previousAt) {
                    val gapAt = previousAt + (point.capturedAtMs - previousAt) / 2L
                    consumptionByTime[gapAt] = null
                    consumptionBreaks += gapAt
                }
                consumptionByTime[point.capturedAtMs] = point.consumptionKwhPer100Km
                previousConsumptionAtMs = point.capturedAtMs
            }
            val speedPointsByTime = trip.chartPoints.associateBy { it.capturedAtMs }
            val timestamps = (consumptionByTime.keys + speedPointsByTime.keys).distinct().sorted()
            val chartPoints = timestamps.map { at ->
                TripHistoryAnalyzer.TripChartPoint(
                    capturedAtMs = at,
                    consumptionKwhPer100Km = consumptionByTime[at],
                    speedKmh = speedPointsByTime[at]?.speedKmh,
                    breakBeforeConsumption = at in consumptionBreaks,
                    breakBeforeSpeed = speedPointsByTime[at]?.breakBeforeSpeed == true
                )
            }
            TripSummary(
                trip = trip,
                averageConsumptionKwhPer100Km = tripGraphPoints
                    .map { it.consumptionKwhPer100Km }
                    .takeIf { it.isNotEmpty() }
                    ?.average(),
                chartPoints = chartPoints
            )
        }

        val dailySummaries = summaries
            .groupBy {
                Instant.ofEpochMilli(it.trip.startedAtMs).atZone(zoneId).toLocalDate()
            }
            .entries
            .sortedByDescending { it.key }
            .map { (date, dayTrips) ->
                DailySummary(
                    date = date,
                    tripCount = dayTrips.size,
                    totalDistanceKm = dayTrips.sumOf { it.trip.distanceKm },
                    averageConsumptionKwhPer100Km = dayTrips.mapNotNull {
                        it.averageConsumptionKwhPer100Km
                    }.takeIf { it.isNotEmpty() }?.average(),
                    averageSpeedKmh = dayTrips.mapNotNull {
                        it.trip.averageSpeedKmh
                    }.takeIf { it.isNotEmpty() }?.average()
                )
            }
        return Report(summaries, dailySummaries)
    }

    /** Arithmetic mean of the same plotted graph values inside the selected time window. */
    fun averageForPeriod(
        batteryGraphPoints: List<BatteryConsumptionAnalyzer.Point>,
        fromAtMs: Long,
        toAtMs: Long = Long.MAX_VALUE
    ): Double? = batteryGraphPoints.asSequence()
        .filter { it.capturedAtMs in fromAtMs..toAtMs }
        .map { it.consumptionKwhPer100Km }
        .filter { it.isFinite() && it >= 0.0 }
        .toList()
        .takeIf { it.isNotEmpty() }
        ?.average()
}
