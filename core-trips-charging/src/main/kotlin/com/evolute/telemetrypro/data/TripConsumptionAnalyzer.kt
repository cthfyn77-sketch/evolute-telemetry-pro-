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
        val averageSpeedKmh: Double?,
        val distanceMeasuredTripCount: Int = tripCount
    ) {
        val averageDistanceKm: Double
            get() = if (distanceMeasuredTripCount > 0) totalDistanceKm / distanceMeasuredTripCount else 0.0
    }

    data class Report(
        val completedTrips: List<TripSummary>,
        val dailySummaries: List<DailySummary>,
        val currentTrip: TripSummary? = null
    ) {
        /** Current trip stays in the chart slot; otherwise pin the latest finished trip there. */
        val displayedTrip: TripSummary?
            get() = currentTrip ?: completedTrips.maxByOrNull { it.trip.endedAtMs }

        /** The pinned finished trip enters this list only after a new current trip starts. */
        val completedTripsForList: List<TripSummary>
            get() {
                if (currentTrip != null) return completedTrips
                val pinnedStart = displayedTrip?.trip?.startedAtMs ?: return completedTrips
                return completedTrips.filterNot { it.trip.startedAtMs == pinnedStart }
            }
    }

    /** Calendar selection stays in the analytics module; UI only renders the returned rows. */
    fun completedTripsForPeriod(
        report: Report,
        filter: TripHistoryPeriod.Filter,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.of("Europe/Moscow")
    ): List<TripSummary> = report.completedTripsForList.filter { summary ->
        TripHistoryPeriod.includes(summary.trip.startedAtMs, filter, nowMs, zoneId)
    }

    fun dailySummaryForDate(report: Report, date: LocalDate): DailySummary? =
        report.dailySummaries.firstOrNull { it.date == date }

    fun analyze(
        tripReport: TripHistoryAnalyzer.Report,
        batteryGraphPoints: List<BatteryConsumptionAnalyzer.Point>,
        zoneId: ZoneId = ZoneId.of("Europe/Moscow"),
        currentTripGraphPoints: List<BatteryConsumptionAnalyzer.Point> = emptyList()
    ): Report {
        val validGraphPoints = batteryGraphPoints.filter {
            it.capturedAtMs > 0L && it.consumptionKwhPer100Km.isFinite() &&
                it.consumptionKwhPer100Km >= 0.0
        }

        fun buildSummary(
            trip: TripHistoryAnalyzer.Trip,
            graphPoints: List<BatteryConsumptionAnalyzer.Point>,
            distanceOffsetKm: Double
        ): TripSummary {
            val tripGraphPoints = graphPoints.filter {
                it.capturedAtMs in trip.startedAtMs..trip.endedAtMs
            }
            val consumptionByTime = linkedMapOf<Long, Double?>()
            val consumptionDistanceByTime = linkedMapOf<Long, Double>()
            val consumptionBreaks = mutableSetOf<Long>()
            var previousConsumptionAtMs: Long? = null
            var previousConsumptionDistanceKm: Double? = null
            tripGraphPoints.sortedBy { it.capturedAtMs }.forEach { point ->
                val previousAt = previousConsumptionAtMs
                if (point.gapBefore && previousAt != null && point.capturedAtMs > previousAt) {
                    val gapAt = previousAt + (point.capturedAtMs - previousAt) / 2L
                    consumptionByTime[gapAt] = null
                    val previousDistance = previousConsumptionDistanceKm ?: point.distanceKm
                    consumptionDistanceByTime[gapAt] =
                        (previousDistance + point.distanceKm) / 2.0 - distanceOffsetKm
                    consumptionBreaks += gapAt
                }
                consumptionByTime[point.capturedAtMs] = point.consumptionKwhPer100Km
                consumptionDistanceByTime[point.capturedAtMs] = point.distanceKm - distanceOffsetKm
                previousConsumptionAtMs = point.capturedAtMs
                previousConsumptionDistanceKm = point.distanceKm
            }

            val speedPointsByTime = trip.chartPoints.associateBy { it.capturedAtMs }
            val timestamps = (consumptionByTime.keys + speedPointsByTime.keys).distinct().sorted()
            val chartPoints = timestamps.map { at ->
                val speedPoint = speedPointsByTime[at]
                TripHistoryAnalyzer.TripChartPoint(
                    capturedAtMs = at,
                    consumptionKwhPer100Km = consumptionByTime[at],
                    speedKmh = speedPoint?.speedKmh,
                    breakBeforeConsumption = at in consumptionBreaks,
                    breakBeforeSpeed = speedPoint?.breakBeforeSpeed == true,
                    distanceKm = consumptionDistanceByTime[at] ?: speedPoint?.distanceKm
                )
            }
            return TripSummary(
                trip = trip,
                // The trip value is the latest rolling-three measurement shown at the end
                // of the same graph, not a second average across all historical graph points.
                averageConsumptionKwhPer100Km = tripGraphPoints
                    .asSequence()
                    .filterNot { it.estimated }
                    .maxByOrNull { it.capturedAtMs }
                    ?.consumptionKwhPer100Km,
                chartPoints = chartPoints
            )
        }

        val summaries = tripReport.completedTrips.map { trip ->
            val distanceBeforeTripKm = tripReport.odometerIntervals.asSequence()
                .filter { it.toAtMs <= trip.startedAtMs }
                .sumOf { it.distanceKm }
            buildSummary(trip, validGraphPoints, distanceBeforeTripKm)
        }

        val currentTrip = tripReport.trips.lastOrNull { !it.completed }?.let { trip ->
            buildSummary(trip, currentTripGraphPoints, 0.0)
        }

        val dailySummaries = summaries
            .groupBy {
                Instant.ofEpochMilli(it.trip.startedAtMs).atZone(zoneId).toLocalDate()
            }
            .entries
            .sortedByDescending { it.key }
            .map { (date, dayTrips) ->
                val measuredTrips = dayTrips.filter { it.trip.distanceAvailable }
                DailySummary(
                    date = date,
                    tripCount = dayTrips.size,
                    totalDistanceKm = measuredTrips.sumOf { it.trip.distanceKm },
                    averageConsumptionKwhPer100Km = dayTrips.mapNotNull {
                        it.averageConsumptionKwhPer100Km
                    }.takeIf { it.isNotEmpty() }?.average(),
                    averageSpeedKmh = dayTrips.mapNotNull {
                        it.trip.averageSpeedKmh
                    }.takeIf { it.isNotEmpty() }?.average(),
                    distanceMeasuredTripCount = measuredTrips.size
                )
            }
        return Report(summaries, dailySummaries, currentTrip)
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
