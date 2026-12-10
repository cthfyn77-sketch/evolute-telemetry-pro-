package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SocConsumptionEngineTest {
    private fun sample(minute: Int, odometer: Double, soc: Double, online: Boolean = true) =
        SocConsumptionEngine.Sample(
            capturedAtMs = minute * 120_000L + 1L,
            odometerKm = odometer,
            socPercent = soc,
            online = online,
            charging = false
        )

    @Test fun fallingSocAcrossGapKeepsFullDistanceAndResetsBaseline() {
        val result = SocConsumptionEngine.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 80.0, online = false),
                sample(10, 102.0, 79.0),
                sample(11, 104.0, 78.0)
            ),
            ignoreElapsedTime = true
        )
        assertEquals(2, result.intervals.size)
        assertEquals(2.0, result.intervals[0].distanceKm, 0.0001)
        assertEquals(1.0, result.intervals[0].socDropPercent, 0.0001)
        assertTrue(result.intervals[0].gapBefore)
        assertEquals(2.0, result.intervals[1].distanceKm, 0.0001)
        assertEquals(1.0, result.intervals[1].socDropPercent, 0.0001)
        assertTrue(!result.intervals[1].gapBefore)
    }

    @Test fun flatSocAcrossGapKeepsDistanceWithoutInventingEnergyUse() {
        val result = SocConsumptionEngine.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 80.0, online = false),
                sample(10, 102.0, 80.0),
                sample(11, 104.0, 79.0)
            ),
            ignoreElapsedTime = true
        )
        assertEquals(2, result.intervals.size)
        assertEquals(2.0, result.intervals[0].distanceKm, 0.0001)
        assertEquals(0.0, result.intervals[0].socDropPercent, 0.0001)
        assertTrue(result.intervals[0].gapBefore)
        assertEquals(2.0, result.intervals[1].distanceKm, 0.0001)
        assertEquals(1.0, result.intervals[1].socDropPercent, 0.0001)
        assertTrue(!result.intervals[1].gapBefore)
    }

    @Test fun risingSocAcrossGapExcludesWholeGapAndStartsFreshBaseline() {
        val result = SocConsumptionEngine.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 101.0, 80.0, online = false),
                sample(10, 102.0, 81.0),
                sample(11, 104.0, 80.0),
                sample(12, 106.0, 79.0)
            ),
            ignoreElapsedTime = true
        )
        assertEquals(1, result.excludedIntervalCount)
        assertEquals(2, result.intervals.size)
        assertEquals(2.0, result.intervals[0].distanceKm, 0.0001)
        assertEquals(1.0, result.intervals[0].socDropPercent, 0.0001)
        assertTrue(result.intervals[0].gapBefore)
        assertEquals(2.0, result.intervals[1].distanceKm, 0.0001)
        assertEquals(1.0, result.intervals[1].socDropPercent, 0.0001)
        assertTrue(!result.intervals[1].gapBefore)
    }

    @Test
    fun odometerRollbackIsExcludedAndNextValidBaselineResumes() {
        val result = SocConsumptionEngine.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, 99.0, 79.0),
                sample(3, 101.0, 78.0),
                sample(4, 103.0, 77.0)
            )
        )

        assertEquals(1, result.excludedIntervalCount)
        assertEquals(2, result.intervals.size)
        assertEquals(2.0, result.intervals[0].distanceKm, 0.0001)
        assertEquals(1.0, result.intervals[0].socDropPercent, 0.0001)
        assertEquals(2.0, result.intervals[1].distanceKm, 0.0001)
        assertEquals(1.0, result.intervals[1].socDropPercent, 0.0001)
    }


    @Test
    fun invalidMeasurementsAndImplausibleOdometerJumpsCannotBecomeConsumptionIntervals() {
        val result = SocConsumptionEngine.analyze(
            listOf(
                sample(1, 100.0, 80.0),
                sample(2, Double.NaN, 79.0),
                sample(3, 200.0, 78.0),
                sample(4, 101.0, 77.0),
                sample(5, 102.0, 76.0)
            )
        )

        assertEquals(1, result.intervals.size)
        assertEquals(1.0, result.intervals.single().distanceKm, 0.0001)
        assertEquals(1.0, result.intervals.single().socDropPercent, 0.0001)
        assertTrue(result.excludedIntervalCount >= 1)
    }

}
