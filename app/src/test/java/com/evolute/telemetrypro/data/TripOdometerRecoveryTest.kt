package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TripOdometerRecoveryTest {
    private fun sample(
        minute: Long,
        odometer: Double,
        online: Boolean = true
    ) = TripHistorySample(
        capturedAtMs = (minute + 1L) * 60_000L,
        odometerKm = odometer,
        socPercent = 80.0,
        online = online,
        ignitionOn = true,
        parked = false
    )

    @Test
    fun reconnectAfterConnectionLossDuringDrivingAddsWholeOdometerDeltaToCurrentTrip() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(0, 100.0),
            sample(1, 100.2),
            sample(2, 100.2, online = false),
            sample(20, 105.2)
        ))

        assertEquals(1, report.trips.size)
        assertEquals(5.2, report.trips.single().distanceKm, 0.0001)
    }

    @Test
    fun connectionLossDoesNotEndTripWithoutIgnitionOrParkingChange() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(0, 100.0),
            sample(1, 100.2),
            // Only 14 minutes without movement before the connection is lost.
            sample(15, 100.2),
            sample(16, 100.2, online = false),
            sample(36, 105.2)
        ))

        assertEquals(1, report.trips.size)
        assertEquals(5.2, report.trips.single().distanceKm, 0.0001)
    }

    @Test
    fun stationaryPauseDoesNotEndTripWhileIgnitionRemainsOnAndNotParked() {
        val stationaryConfirmedAt = 16L
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(0, 100.0),
            sample(1, 100.2),
            // A long stationary pause does not end a trip while ignition is on and parking is off.
            sample(stationaryConfirmedAt, 100.2),
            sample(17, 100.2, online = false),
            // The vehicle travelled 5 km while disconnected.
            sample(37, 105.2)
        ))

        assertEquals(1, report.trips.size)
        assertEquals(5.2, report.trips.single().distanceKm, 0.0001)
    }

    @Test
    fun shortIntervalDoesNotGetFiveKilometreMinimumAllowance() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(0, 100.0),
            sample(1, 104.0)
        ))

        assertEquals(1, report.trips.size)
        assertEquals(0.0, report.trips.single().distanceKm, 0.0001)
        assertEquals(1, report.ignoredOdometerJumps)
    }

    @Test
    fun acceptsOneTenthKilometreRoundingToleranceAt180KmhBoundary() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(0, 100.0),
            sample(1, 103.1)
        ))

        assertEquals(1, report.trips.size)
        assertEquals(3.1, report.trips.single().distanceKm, 0.0001)
    }

    @Test
    fun rejectsDistanceAbove180KmhBoundaryEvenWithRoundingTolerance() {
        val report = TripHistoryAnalyzer.analyze(listOf(
            sample(0, 100.0),
            sample(1, 103.2)
        ))

        assertEquals(1, report.trips.size)
        assertEquals(0.0, report.trips.single().distanceKm, 0.0001)
        assertEquals(1, report.ignoredOdometerJumps)
    }
}
