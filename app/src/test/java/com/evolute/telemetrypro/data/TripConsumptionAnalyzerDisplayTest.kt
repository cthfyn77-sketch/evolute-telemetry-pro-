package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripConsumptionAnalyzerDisplayTest {
    private fun summary(start: Long, end: Long) = TripConsumptionAnalyzer.TripSummary(
        trip = TripHistoryAnalyzer.Trip(
            startedAtMs = start, endedAtMs = end,
            startOdometerKm = 10.0, endOdometerKm = 11.0, distanceKm = 1.0,
            startSocPercent = null, endSocPercent = null
        ),
        averageConsumptionKwhPer100Km = null,
        chartPoints = emptyList()
    )

    @Test fun latestCompletedTripStaysInMainChartSlotUntilNextTripStarts() {
        val earlier = summary(1_000L, 2_000L)
        val latest = summary(3_000L, 4_000L)
        val report = TripConsumptionAnalyzer.Report(listOf(earlier, latest), emptyList())
        assertEquals(latest, report.displayedTrip)
        assertEquals(listOf(earlier), report.completedTripsForList)
    }

    @Test fun startingNewTripMovesAllFinishedTripsToCompletedList() {
        val finished = summary(1_000L, 2_000L)
        val active = TripConsumptionAnalyzer.TripSummary(
            trip = TripHistoryAnalyzer.Trip(
                startedAtMs = 3_000L, endedAtMs = 3_000L,
                startOdometerKm = 11.0, endOdometerKm = 11.0, distanceKm = 0.2,
                startSocPercent = null, endSocPercent = null, completed = false
            ),
            averageConsumptionKwhPer100Km = null,
            chartPoints = emptyList()
        )
        val report = TripConsumptionAnalyzer.Report(listOf(finished), emptyList(), active)
        assertEquals(active, report.displayedTrip)
        assertEquals(listOf(finished), report.completedTripsForList)
    }

    @Test fun coreSelectsCompletedTripsByStartDateForPeriod() {
        val zone = java.time.ZoneId.of("UTC")
        val todayAt = java.time.Instant.parse("2026-12-10T08:00:00Z").toEpochMilli()
        val yesterdayAt = java.time.Instant.parse("2026-12-09T20:00:00Z").toEpochMilli()
        val today = summary(todayAt, todayAt + 60_000L)
        val yesterday = summary(yesterdayAt, yesterdayAt + 60_000L)
        val report = TripConsumptionAnalyzer.Report(listOf(yesterday, today), emptyList())
        val selected = TripConsumptionAnalyzer.completedTripsForPeriod(
            report,
            TripHistoryPeriod.Filter.TODAY,
            java.time.Instant.parse("2026-12-10T12:00:00Z").toEpochMilli(),
            zone
        )
        assertEquals(listOf(today), selected)
    }

    @Test fun coreResolvesDailySummaryByDate() {
        val date = java.time.LocalDate.parse("2026-12-10")
        val summary = TripConsumptionAnalyzer.DailySummary(
            date = date,
            tripCount = 2,
            totalDistanceKm = 31.0,
            averageConsumptionKwhPer100Km = 15.2,
            averageSpeedKmh = 42.0,
            distanceMeasuredTripCount = 1
        )
        val report = TripConsumptionAnalyzer.Report(emptyList(), listOf(summary))
        assertEquals(summary, TripConsumptionAnalyzer.dailySummaryForDate(report, date))
    }

    @Test fun emptyReportHasNoPinnedTrip() {
        val report = TripConsumptionAnalyzer.Report(emptyList(), emptyList())
        assertNull(report.displayedTrip)
        assertEquals(emptyList<TripConsumptionAnalyzer.TripSummary>(), report.completedTripsForList)
    }
}
