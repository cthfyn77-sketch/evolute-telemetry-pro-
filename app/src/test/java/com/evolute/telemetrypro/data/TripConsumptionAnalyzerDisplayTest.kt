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

    @Test fun emptyReportHasNoPinnedTrip() {
        val report = TripConsumptionAnalyzer.Report(emptyList(), emptyList())
        assertNull(report.displayedTrip)
        assertEquals(emptyList<TripConsumptionAnalyzer.TripSummary>(), report.completedTripsForList)
    }
}
