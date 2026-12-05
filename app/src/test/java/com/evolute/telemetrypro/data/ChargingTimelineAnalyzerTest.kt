package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargingTimelineAnalyzerTest {
    private fun sample(
        time: Long,
        soc: Double,
        charging: Boolean,
        gapBefore: Boolean = false
    ) = SocSample(time, soc, 100.0, true, null, charging, null, gapBefore)

    @Test fun delayedChargingShowsCableConnectionOnly() {
        val timeline = ChargingTimelineAnalyzer.analyze(listOf(
            sample(1_000, 50.0, false),
            sample(31_000, 50.0, true),
            sample(61_000, 50.0, true),
            sample(91_000, 50.0, true)
        ))
        assertEquals(listOf(ChargingTimelineAnalyzer.EventType.CABLE_CONNECTED), timeline.events.map { it.type })
        assertTrue(timeline.periods.isEmpty())
    }

    @Test fun actualSocIncreaseCreatesStartPeriodAndEndEventOnlyAfterCableRemoval() {
        val timeline = ChargingTimelineAnalyzer.analyze(listOf(
            sample(1_000, 50.0, false),
            sample(31_000, 50.0, true),
            sample(61_000, 50.0, true),
            sample(91_000, 51.0, true),
            sample(121_000, 52.0, true),
            sample(151_000, 52.0, false)
        ))
        assertEquals(
            listOf(
                ChargingTimelineAnalyzer.EventType.CABLE_CONNECTED,
                ChargingTimelineAnalyzer.EventType.CHARGING_STARTED,
                ChargingTimelineAnalyzer.EventType.CHARGING_ENDED
            ),
            timeline.events.map { it.type }
        )
        assertEquals(91_000L, timeline.events[1].atMs)
        assertEquals(121_000L, timeline.events[2].atMs)
        assertEquals(1, timeline.periods.size)
        assertEquals(91_000L, timeline.periods.single().startedAtMs)
        assertEquals(121_000L, timeline.periods.single().endedAtMs)
        assertTrue(timeline.periods.single().completed)
    }

    @Test fun connectedButNoSocIncreaseNeverShowsEnergyAnimationPeriod() {
        val timeline = ChargingTimelineAnalyzer.analyze(listOf(
            sample(1_000, 42.0, true),
            sample(31_000, 42.0, true),
            sample(61_000, 42.0, false)
        ))
        assertEquals(listOf(ChargingTimelineAnalyzer.EventType.CABLE_CONNECTED), timeline.events.map { it.type })
        assertTrue(timeline.periods.isEmpty())
    }

    @Test fun openChargingPeriodHasNoFalseEndMarker() {
        val timeline = ChargingTimelineAnalyzer.analyze(listOf(
            sample(1_000, 60.0, false),
            sample(31_000, 60.0, true),
            sample(61_000, 61.0, true),
            sample(91_000, 62.0, true)
        ))
        assertEquals(
            listOf(
                ChargingTimelineAnalyzer.EventType.CABLE_CONNECTED,
                ChargingTimelineAnalyzer.EventType.CHARGING_STARTED
            ),
            timeline.events.map { it.type }
        )
        assertFalse(timeline.periods.single().completed)
    }

    @Test fun telemetryGapDoesNotCreateAnotherChargeStartOrEnd() {
        val timeline = ChargingTimelineAnalyzer.analyze(listOf(
            sample(1_000, 60.0, true),
            sample(31_000, 61.0, true),
            sample(300_000, 66.0, true, gapBefore = true),
            sample(330_000, 67.0, true),
            sample(360_000, 68.0, true),
            sample(390_000, 68.0, false)
        ))
        assertEquals(
            listOf(
                ChargingTimelineAnalyzer.EventType.CABLE_CONNECTED,
                ChargingTimelineAnalyzer.EventType.CHARGING_STARTED,
                ChargingTimelineAnalyzer.EventType.CHARGING_ENDED
            ),
            timeline.events.map { it.type }
        )
        assertEquals(31_000L, timeline.events[1].atMs)
        assertEquals(360_000L, timeline.events[2].atMs)
        assertEquals(1, timeline.periods.size)
        assertEquals(31_000L, timeline.periods.single().startedAtMs)
        assertEquals(360_000L, timeline.periods.single().endedAtMs)
        assertTrue(timeline.periods.single().completed)
    }

    @Test fun cableRemovalWithoutObservedEnergyDoesNotCreateStartOrEnd() {
        val timeline = ChargingTimelineAnalyzer.analyze(listOf(
            sample(1_000, 40.0, false),
            sample(31_000, 40.0, true),
            sample(61_000, 40.0, false)
        ))
        assertEquals(1, timeline.events.size)
        assertEquals(ChargingTimelineAnalyzer.EventType.CABLE_CONNECTED, timeline.events.single().type)
        assertTrue(timeline.periods.isEmpty())
    }
}
