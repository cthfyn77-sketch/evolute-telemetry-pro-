package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeConsumptionAnalyzerTest {
    private fun trip(
        start: Long,
        distanceKm: Double,
        socConsumedPercent: Double,
        intervalCount: Int = 1,
        completed: Boolean = true
    ) = TripHistoryAnalyzer.Trip(
        startedAtMs = start,
        endedAtMs = start + 60_000L,
        startOdometerKm = 0.0,
        endOdometerKm = distanceKm,
        distanceKm = distanceKm,
        startSocPercent = null,
        endSocPercent = null,
        efficiencyDistanceKm = distanceKm,
        efficiencySocConsumedPercent = socConsumedPercent,
        efficiencyIntervalCount = intervalCount,
        completed = completed
    )

    @Test
    fun currentTripTakesPriorityOverCompletedHistory() {
        val result = HomeConsumptionAnalyzer.analyze(listOf(
            trip(1, 100.0, 20.0),
            trip(2, 10.0, 4.0, completed = false)
        ))

        assertEquals("Текущий", result.label)
        // 4% of 52 kWh over 10 km = 20.8 kWh/100 km.
        assertEquals(20.8, result.valueKwhPer100Km!!, 0.0001)
        assertEquals(1, result.measuredTripCount)
    }

    @Test
    fun averageIsWeightedByTotalEnergyAndDistance() {
        val result = HomeConsumptionAnalyzer.analyze(listOf(
            trip(1, 10.0, 4.0),  // 20.8 kWh/100 km
            trip(2, 90.0, 13.0)  // 7.51 kWh/100 km
        ))

        assertEquals("Средний", result.label)
        // 17% SOC * 52 kWh / 100 km * 100.
        assertEquals(8.84, result.valueKwhPer100Km!!, 0.0001)
        assertEquals(2, result.measuredTripCount)
    }

    @Test
    fun currentTripWithoutAcceptedSocIntervalsShowsCurrentWithoutInventingValue() {
        val result = HomeConsumptionAnalyzer.analyze(listOf(
            trip(1, 20.0, 0.0, intervalCount = 0, completed = false)
        ))

        assertEquals("Текущий", result.label)
        assertNull(result.valueKwhPer100Km)
    }

    @Test
    fun onlyLatestTwentyCompletedTripsAreUsed() {
        val trips = (1L..21L).map { index ->
            trip(index, 10.0, if (index == 21L) 20.0 else 1.0)
        }
        val result = HomeConsumptionAnalyzer.analyze(trips)

        assertEquals("Средний", result.label)
        // Latest 20 include index 2..21: 39% SOC over 200 km.
        assertEquals(10.14, result.valueKwhPer100Km!!, 0.0001)
        assertEquals(20, result.measuredTripCount)
    }

    @Test
    fun confirmedDrivingStateUsesHistoricalAverageUntilCurrentTripHasMeasurements() {
        val result = HomeConsumptionAnalyzer.analyze(
            listOf(trip(1, 100.0, 20.0)),
            currentDrivingState = true
        )
        assertEquals("Текущий", result.label)
        // 20% of 52 kWh over 100 km is the initial value for a newly started trip.
        assertEquals(10.4, result.valueKwhPer100Km!!, 0.0001)
        assertEquals(1, result.measuredTripCount)
    }

    @Test
    fun currentTripStartsWithWeightedHistoricalAverageUntilItsFirstAcceptedSocInterval() {
        val result = HomeConsumptionAnalyzer.analyze(
            listOf(
                trip(1, 10.0, 4.0),
                trip(2, 90.0, 13.0),
                trip(3, 10.0, 0.0, intervalCount = 0, completed = false)
            ),
            currentDrivingState = true
        )

        assertEquals("Текущий", result.label)
        assertEquals(8.84, result.valueKwhPer100Km!!, 0.0001)
        assertEquals(2, result.measuredTripCount)
    }

    @Test
    fun confirmedParkedStateShowsWeightedAverageInsteadOfOpenTrip() {
        val result = HomeConsumptionAnalyzer.analyze(
            listOf(
                trip(1, 10.0, 4.0),
                trip(2, 10.0, 2.0, completed = false)
            ),
            currentDrivingState = false
        )
        assertEquals("Средний", result.label)
        assertEquals(20.8, result.valueKwhPer100Km!!, 0.0001)
    }

}
