package com.evolute.core.trips.charging

import com.evolute.core.contracts.ChargingSessionRecord
import com.evolute.core.contracts.TripRecord
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ChargingSessionTrackerTest {
    private class MemoryRepository : TripChargingRepository {
        private val trips = mutableListOf<TripRecord>()
        private val sessions = mutableListOf<ChargingSessionRecord>()
        override fun loadActiveTrip(): TripRecord? = trips.lastOrNull { it.endedAtUtc == null }
        override fun saveTrip(record: TripRecord) {
            trips.removeAll { it.tripId == record.tripId }
            trips += record
        }
        override fun loadTrips(): List<TripRecord> = trips.toList()
        override fun loadActiveChargingSession(): ChargingSessionRecord? =
            sessions.lastOrNull { it.cableDisconnectedAtUtc == null && it.status != "COMPLETED" }
        override fun saveChargingSession(record: ChargingSessionRecord) {
            sessions.removeAll { it.sessionId == record.sessionId }
            sessions += record
        }
        override fun loadChargingSessions(): List<ChargingSessionRecord> = sessions.toList()
    }

    @Test fun energyPauseDoesNotFinishSession() {
        val t = ChargingSessionTracker()
        val at = Instant.EPOCH
        val session = t.cableConnected(at)
        t.energyStarted(at.plusSeconds(60))
        t.energyStopped(at.plusSeconds(120))
        assertEquals(session.sessionId, t.current()!!.sessionId)
        assertEquals("COMPLETED", t.cableDisconnected(at.plusSeconds(180))!!.status)
        assertNull(t.current())
    }

    @Test fun energyTransferRequiresConsecutiveSocRiseAndSessionSurvivesRestart() {
        val repository = MemoryRepository()
        val at = Instant.EPOCH
        val tracker = ChargingSessionTracker(repository)

        tracker.observeTelemetry(true, 80.0, at, 30.0)
        val connected = tracker.current()!!
        assertEquals("CONNECTED", connected.status)
        assertNull(connected.firstEnergyAtUtc)

        tracker.observeTelemetry(true, 80.1, at.plusSeconds(60), 31.0)
        assertEquals(at.plusSeconds(60), tracker.current()!!.firstEnergyAtUtc)
        assertEquals(30.0, tracker.current()!!.batteryTemperatureBeforeC!!, 0.001)
        assertEquals(31.0, tracker.current()!!.batteryTemperatureAfterC!!, 0.001)
        tracker.observeTelemetry(true, 80.1, at.plusSeconds(90), 31.0)
        assertEquals(at.plusSeconds(60), tracker.current()!!.lastEnergyAtUtc)
        tracker.observeTelemetry(true, 80.2, at.plusSeconds(120), 32.0)
        assertEquals(at.plusSeconds(120), tracker.current()!!.lastEnergyAtUtc)
        assertEquals(32.0, tracker.current()!!.batteryTemperatureAfterC!!, 0.001)

        // Recreate the tracker as if Android had restarted. The cable session is
        // restored, but the first post-restart sample cannot be paired across process loss.
        val restored = ChargingSessionTracker(repository)
        restored.observeTelemetry(true, 80.2, at.plusSeconds(150), 33.0)
        assertEquals(at.plusSeconds(120), restored.current()!!.lastEnergyAtUtc)
        restored.observeTelemetry(true, 80.3, at.plusSeconds(180), 34.0)
        assertEquals(at.plusSeconds(180), restored.current()!!.lastEnergyAtUtc)
        assertEquals(30.0, restored.current()!!.batteryTemperatureBeforeC!!, 0.001)
        assertEquals(34.0, restored.current()!!.batteryTemperatureAfterC!!, 0.001)

        val completed = restored.observeTelemetry(false, 80.3, at.plusSeconds(240))
        assertNull(completed)
        assertEquals("COMPLETED", repository.loadChargingSessions().single().status)
        assertEquals(at.plusSeconds(180), repository.loadChargingSessions().single().lastEnergyAtUtc)
    }


    @Test
    fun tinySocFluctuationsAndSocDropsDoNotCountAsEnergyTransfer() {
        val tracker = ChargingSessionTracker()
        val at = Instant.EPOCH
        tracker.observeTelemetry(true, 80.0, at)
        tracker.observeTelemetry(true, 79.9, at.plusSeconds(30))
        assertNull(tracker.current()!!.firstEnergyAtUtc)

        tracker.observeTelemetry(true, 79.94, at.plusSeconds(60))
        assertNull(tracker.current()!!.firstEnergyAtUtc)

        tracker.observeTelemetry(true, 79.99, at.plusSeconds(90))
        assertEquals(at.plusSeconds(90), tracker.current()!!.firstEnergyAtUtc)
    }

    @Test fun unknownCableStateBreaksSocAdjacencyWithoutEndingSession() {
        val tracker = ChargingSessionTracker()
        val at = Instant.EPOCH
        tracker.observeTelemetry(true, 75.0, at)
        tracker.observeTelemetry(null, null, at.plusSeconds(30))
        tracker.observeTelemetry(true, 76.0, at.plusSeconds(60))
        assertNull(tracker.current()!!.firstEnergyAtUtc)
        tracker.observeTelemetry(true, 76.1, at.plusSeconds(90))
        assertEquals(at.plusSeconds(90), tracker.current()!!.firstEnergyAtUtc)
    }
}
