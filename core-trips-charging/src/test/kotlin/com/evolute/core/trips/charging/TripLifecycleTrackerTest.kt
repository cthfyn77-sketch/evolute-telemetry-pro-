package com.evolute.core.trips.charging

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class TripLifecycleTrackerTest {
    private val at = Instant.parse("2026-12-09T00:00:00Z")

    @Test
    fun startRequiresReadyConfirmedMovementAndAtLeast500Meters() {
        val tracker = TripLifecycleTracker()
        assertNull(tracker.observeStart(TripStartEvidence(true, true, 0.499, 100.0, 80.0), at))
        assertNull(tracker.observeStart(TripStartEvidence(false, true, 0.6, 100.0, 80.0), at))
        assertNull(tracker.observeStart(TripStartEvidence(null, true, 0.6, 100.0, 80.0), at))
        assertNull(tracker.observeStart(TripStartEvidence(true, false, 0.6, 100.0, 80.0), at))
        assertNotNull(tracker.observeStart(TripStartEvidence(true, true, 0.5, 100.0, 80.0), at))
    }

    @Test
    fun stopRequiresConfirmedTerminationAndNonDecreasingOdometer() {
        val tracker = TripLifecycleTracker()
        tracker.observeStart(TripStartEvidence(true, true, 0.5, 100.0, 80.0), at)
        assertNull(tracker.observeStop(TripStopEvidence(false, 101.0, 79.0), at.plusSeconds(60)))
        assertNull(tracker.observeStop(TripStopEvidence(true, 99.0, 79.0), at.plusSeconds(90)))
        assertNotNull(tracker.observeStop(TripStopEvidence(true, 101.0, 79.0), at.plusSeconds(120)))
        assertNull(tracker.current())
    }

    @Test
    fun telemetryLossDoesNotEndTrip() {
        val tracker = TripLifecycleTracker()
        tracker.observeStart(TripStartEvidence(true, true, 0.5, 100.0, 80.0), at)
        assertNull(tracker.observeStop(TripStopEvidence(false, 101.0, 79.0), at.plusSeconds(60)))
        assertNotNull(tracker.current())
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
}
