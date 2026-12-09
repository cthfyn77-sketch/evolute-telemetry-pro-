package com.evolute.core.trips.charging

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class TripLifecycleTrackerTest {
    private val at = Instant.parse("2026-12-09T00:00:00Z")

    @Test
    fun startRequiresIgnitionOnAndParkingOffWithoutReadyOrDistanceThreshold() {
        val tracker = TripLifecycleTracker()
        assertNull(tracker.observeStart(TripStartEvidence(false, false, 100.0, 80.0), at))
        assertNull(tracker.observeStart(TripStartEvidence(true, true, 100.0, 80.0), at))
        assertNull(tracker.observeStart(TripStartEvidence(null, false, 100.0, 80.0), at))
        val trip = tracker.observeStart(TripStartEvidence(true, false, 100.0, 80.0), at)
        assertNotNull(trip)
        assertEquals(100.0, trip!!.startOdometerKm!!, 0.001)
        assertEquals("ACTIVE", trip.status)
    }

    @Test
    fun parkingOnEndsTripEvenWhenOdometerRollsBackOrIsUnavailable() {
        val tracker = TripLifecycleTracker()
        tracker.observeStart(TripStartEvidence(true, false, 100.0, 80.0), at)
        assertNull(tracker.observeStop(TripStopEvidence(false, 101.0, 79.0), at.plusSeconds(60)))
        tracker.observeProgress(101.25, 79.0)
        val completed = tracker.observeStop(TripStopEvidence(true, 99.0, 78.0), at.plusSeconds(90))
        assertNotNull(completed)
        assertEquals("COMPLETED", completed!!.status)
        assertEquals(101.25, completed.endOdometerKm!!, 0.001)
        assertEquals(78.0, completed.endSocPercent!!, 0.001)
        assertNull(tracker.current())
    }

    @Test
    fun missingParkingSignalDoesNotEndTrip() {
        val tracker = TripLifecycleTracker()
        tracker.observeStart(TripStartEvidence(true, false, 100.0, 80.0), at)
        assertNull(tracker.observeStop(TripStopEvidence(null, 101.0, 79.0), at.plusSeconds(60)))
        assertNotNull(tracker.current())
    }

    @Test
    fun activeTripCanBeRecovered() {
        val first = TripLifecycleTracker()
        val active = first.observeStart(TripStartEvidence(true, false, 100.0, 80.0), at)!!
        val restarted = TripLifecycleTracker()
        restarted.recover(active)
        assertEquals(active, restarted.current())
    }

    @Test
    fun tripChargeTripUses15And10MinuteWindows() {
        val stopped = at
        val charge = at.plusSeconds(15 * 60)
        val ended = charge.plusSeconds(3600)
        assertTrue(TripChargeLinker.shouldLink(stopped, charge, ended, ended.plusSeconds(600), true))
        assertFalse(TripChargeLinker.shouldLink(stopped, charge.plusSeconds(1), ended, ended.plusSeconds(600), true))
        assertFalse(TripChargeLinker.shouldLink(stopped, charge, ended, ended.plusSeconds(601), true))
    }

    @Test
    fun startsAndStopsWhenOdometerIsMissing() {
        val tracker = TripLifecycleTracker()
        val active = tracker.observeStart(TripStartEvidence(true, false, null, null), at)
        assertNotNull(active)
        assertNull(active!!.startOdometerKm)
        val completed = tracker.observeStop(TripStopEvidence(true, null, null), at.plusSeconds(60))
        assertNotNull(completed)
        assertNull(completed!!.endOdometerKm)
        assertNull(tracker.current())
    }

}
