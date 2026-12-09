package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripHistoryStateTest {
    private fun sample(
        minute: Long,
        odo: Double,
        ignitionOn: Boolean?,
        parked: Boolean?,
        online: Boolean = true,
        charging: Boolean = false,
        soc: Double = 80.0,
        ready: Boolean? = null
    ) = TripHistorySample(
        capturedAtMs = minute * 60_000L,
        odometerKm = odo,
        socPercent = soc,
        online = online,
        charging = charging,
        ignitionOn = ignitionOn,
        parked = parked,
        ready = ready
    )

    @Test
    fun startsOnlyAfterTwoConsecutiveActiveSnapshots() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1, 100.0, false, true),
            sample(2, 100.0, false, true),
            sample(3, 100.0, true, false, ready = true),
            sample(4, 100.1, true, false, ready = true),
            sample(5, 100.2, true, false, ready = true),
            sample(6, 100.3, true, false, ready = true),
            sample(7, 100.4, true, false, ready = true),
            sample(8, 100.5, true, false, ready = true)
        ), nowMs = 8 * 60_000L)

        assertEquals(1, report.trips.size)
        val trip = report.trips.single()
        assertFalse(trip.completed)
        assertEquals(3 * 60_000L, trip.startedAtMs)
        assertEquals(0.5, trip.distanceKm, 0.0001)
    }

    @Test
    fun endsOnlyAfterTwoConsecutiveParkedOrIgnitionOffSnapshots() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1, 100.0, true, false),
            sample(2, 100.1, true, false),
            sample(3, 100.2, true, true),
            sample(4, 100.3, true, false),
            sample(5, 100.4, true, false),
            sample(6, 100.5, false, null),
            sample(7, 100.5, false, null)
        ), nowMs = 7 * 60_000L)

        assertEquals(1, report.trips.size)
        assertTrue(report.trips.single().completed)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
        assertEquals(6 * 60_000L, report.trips.single().endedAtMs)
    }

    @Test
    fun missingOrOfflineStateDoesNotCloseAnOpenTrip() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1, 100.0, true, false),
            sample(2, 100.2, true, false),
            sample(3, 100.4, true, false),
            sample(4, 100.5, true, false),
            sample(5, 100.5, null, null),
            sample(6, 100.5, null, null, online = false),
            sample(7, 100.5, null, null)
        ), nowMs = 7 * 60_000L)

        assertEquals(1, report.trips.size)
        assertFalse(report.trips.single().completed)
    }

    @Test
    fun nearbyChargeAndResumeMergeDrivingLegsIntoOneTrip() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1, 100.0, true, false),
            sample(2, 100.3, true, false),
            sample(3, 100.5, true, false),
            sample(4, 100.5, false, null),
            sample(5, 100.5, false, null),
            sample(6, 100.5, false, true, charging = true),
            sample(7, 100.5, false, true, charging = true),
            sample(8, 100.5, false, true),
            sample(9, 100.5, true, false),
            sample(10, 100.6, true, false),
            sample(11, 100.7, true, false),
            sample(12, 100.7, false, true),
            sample(13, 100.7, false, true)
        ), nowMs = 13 * 60_000L)

        assertEquals(1, report.trips.size)
        assertTrue(report.trips.single().completed)
        assertEquals(0.7, report.trips.single().distanceKm, 0.0001)
        assertEquals(1 * 60_000L, report.trips.single().startedAtMs)
    }

    @Test
    fun readySignalAloneCanStartTripAfterHalfKilometreMovement() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(1, 50.0, null, null, ready = true),
            sample(2, 50.1, null, null, ready = true),
            sample(3, 50.2, null, null, ready = true),
            sample(4, 50.3, null, null, ready = true),
            sample(5, 50.4, null, null, ready = true),
            sample(6, 50.5, null, null, ready = true)
        ), nowMs = 6 * 60_000L)
        assertEquals(1, report.trips.size)
        assertEquals(0.5, report.trips.single().distanceKm, 0.0001)
        assertEquals(1 * 60_000L, report.trips.single().startedAtMs)
    }

    @Test
    fun currentDrivingStateRequiresTwoFreshMatchingSnapshots() {
        val active = listOf(
            sample(1, 100.0, true, false),
            sample(2, 100.1, true, false)
        )
        assertEquals(true, TripHistoryAnalyzer.currentDrivingState(active, nowMs = 2 * 60_000L + 30_000L))
        assertNull(TripHistoryAnalyzer.currentDrivingState(active, nowMs = 5 * 60_000L))
        assertNull(TripHistoryAnalyzer.currentDrivingState(
            active + sample(3, 100.1, null, null),
            nowMs = 3 * 60_000L
        ))
        val parked = listOf(
            sample(1, 100.0, false, null),
            sample(2, 100.0, false, null)
        )
        assertEquals(false, TripHistoryAnalyzer.currentDrivingState(parked, nowMs = 2 * 60_000L + 30_000L))
    }
}
