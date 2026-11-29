package com.evolute.telemetrypro

import com.evolute.telemetrypro.data.SocSample
import org.junit.Assert.assertEquals
import org.junit.Test

class SocHistoryChartTest {
    @Test
    fun duplicateTimestampsUseDistinctStablePositions() {
        val positions = (0..2).map { index ->
            socHistoryPointX(index, 1_000L, 1_000L, 1_000L, 2f, 102f, 3, true)
        }
        assertEquals(listOf(2f, 52f, 102f), positions)
    }

    @Test
    fun singlePointStaysAtLeftPlotBoundary() {
        assertEquals(
            2f,
            socHistoryPointX(0, 5_000L, 5_000L, 5_000L, 2f, 102f, 1, false),
            0.001f
        )
    }

    @Test
    fun uniqueTimestampsKeepTimeProportionalPositions() {
        assertEquals(
            27f,
            socHistoryPointX(1, 1_250L, 1_000L, 2_000L, 2f, 102f, 3, false),
            0.001f
        )
    }

    @Test
    fun duplicateInsideSeriesSwitchesToIndexScale() {
        val positions = listOf(1_000L, 1_000L, 2_000L).mapIndexed { index, time ->
            socHistoryPointX(index, time, 1_000L, 2_000L, 0f, 100f, 3, true)
        }
        assertEquals(listOf(0f, 50f, 100f), positions)
    }

    @Test
    fun emptyHistoryResetsSelectionToZero() {
        assertEquals(0, selectedSocHistoryIndex(emptyList(), sampleAt(1_000L)))
    }

    @Test
    fun singlePointIsSelectedForAnyPreviousMeasurement() {
        val samples = listOf(sampleAt(5_000L))
        assertEquals(0, selectedSocHistoryIndex(samples, null))
        assertEquals(0, selectedSocHistoryIndex(samples, sampleAt(5_000L)))
        assertEquals(0, selectedSocHistoryIndex(samples, sampleAt(9_000L)))
    }

    @Test
    fun periodRefreshKeepsNearestPreviouslySelectedMeasurement() {
        val samples = listOf(sampleAt(1_000L), sampleAt(2_000L), sampleAt(3_000L))
        assertEquals(1, selectedSocHistoryIndex(samples, sampleAt(2_100L)))
        assertEquals(2, selectedSocHistoryIndex(samples, sampleAt(3_000L)))
    }

    @Test
    fun selectionOutsideNewPeriodMovesToNewestAvailablePoint() {
        val samples = listOf(sampleAt(10_000L), sampleAt(20_000L))
        assertEquals(1, selectedSocHistoryIndex(samples, sampleAt(5_000L)))
        assertEquals(1, selectedSocHistoryIndex(samples, sampleAt(25_000L)))
    }

    @Test
    fun duplicateTimestampSelectionUsesSocAndOdometerToKeepSameMeasurement() {
        val samples = listOf(
            sampleAt(2_000L, soc = 70.0, odometer = 101.0),
            sampleAt(2_000L, soc = 65.0, odometer = 102.0),
            sampleAt(3_000L, soc = 60.0, odometer = 103.0)
        )
        val previouslySelected = sampleAt(2_000L, soc = 65.0, odometer = 102.0)
        assertEquals(1, selectedSocHistoryIndex(samples, previouslySelected))
    }

    private fun sampleAt(
        time: Long,
        soc: Double = 50.0,
        odometer: Double = 100.0
    ) = SocSample(
        capturedAtMs = time,
        soc = soc,
        odometer = odometer,
        online = true,
        ready = null,
        charging = false,
        batteryTemp = null,
        gapBefore = false
    )
}
