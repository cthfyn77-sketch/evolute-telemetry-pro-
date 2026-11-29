package com.evolute.telemetrypro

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
    fun singlePointStaysCenteredAtLeftPlotBoundary() {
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
}
