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

    @Test fun averageIsWeightedByTotalEnergyAndDistanceNotTripArithmeticMean() {
        val result = HomeConsumptionAnalyzer.analyze(listOf(
            trip(1_000L, distanceKm = 10.0, socConsumedPercent = 2.0),
            trip(2_000L, distanceKm = 100.0, socConsumedPercent = 10.0)
        ))

        // (1.04 kWh + 5.2 kWh) / 110 km * 100.
        assertEquals(5.67272727, result.valueKwhPer100Km!!, 0.000001)
        assertEquals("Средний", result.label)
        assertEquals(2, result.measuredTripCount)
    }

    @Test fun onlyLatestTwentyCompletedTripsContribute() {
        val trips = buildList {
            add(trip(1_000L, distanceKm = 100.0, socConsumedPercent = 100.0))
            for (index in 1..20) {
                add(trip(index * 2_000L, distanceKm = 10.0, socConsumedPercent = 1.0))
            }
        }

        val result = HomeConsumptionAnalyzer.analyze(trips)

        assertEquals(5.2, result.valueKwhPer100Km!!, 0.000001)
        assertEquals(20, result.measuredTripCount)
    }

    @Test fun currentTripTakesPrecedenceOverCompletedTripAverage() {
        val result = HomeConsumptionAnalyzer.analyze(listOf(
            trip(1_000L, distanceKm = 100.0, socConsumedPercent = 10.0),
            trip(2_000L, distanceKm = 10.0, socConsumedPercent = 2.0, completed = false)
        ))

        assertEquals(10.4, result.valueKwhPer100Km!!, 0.000001)
        assertEquals("Текущий", result.label)
        assertEquals(1, result.measuredTripCount)
    }

    @Test fun currentTripWithoutMeasuredSocIntervalsDoesNotFallBackToHistory() {
        val result = HomeConsumptionAnalyzer.analyze(listOf(
            trip(1_000L, distanceKm = 100.0, socConsumedPercent = 10.0),
            trip(2_000L, distanceKm = 2.0, socConsumedPercent = 0.0,
                intervalCount = 0, completed = false)
        ))

        assertNull(result.valueKwhPer100Km)
        assertEquals("Текущий", result.label)
        assertEquals(0, result.measuredTripCount)
    }

    @Test fun completedTripsWithoutMeasuredSocIntervalsAreIgnored() {
        val result = HomeConsumptionAnalyzer.analyze(listOf(
            trip(1_000L, distanceKm = 10.0, socConsumedPercent = 1.0),
            trip(2_000L, distanceKm = 100.0, socConsumedPercent = 50.0, intervalCount = 0)
        ))

        assertEquals(5.2, result.valueKwhPer100Km!!, 0.000001)
        assertEquals("Средний", result.label)
        assertEquals(1, result.measuredTripCount)
    }

    @Test fun noMeasuredCompletedTripsReturnsNoInventedValue() {
        val result = HomeConsumptionAnalyzer.analyze(emptyList())

        assertNull(result.valueKwhPer100Km)
        assertEquals("Средний", result.label)
        assertEquals(0, result.measuredTripCount)
    }
}
