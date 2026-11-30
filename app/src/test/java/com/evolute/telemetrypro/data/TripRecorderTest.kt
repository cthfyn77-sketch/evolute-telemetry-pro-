package com.evolute.telemetrypro.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TripRecorderTest {
    @After fun closeDatabase() {
        SnapshotDb.get(RuntimeEnvironment.getApplication()).close()
    }

    @Test fun offlineMarkerCannotBeUsedAsTripMovementBaselineAfterRecovery() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val recorder = TripRecorder()
            val baseline = TelemetrySnapshot(90.0, 10.0, null, true, true, null,
                mapOf("lat" to "55.75", "lon" to "37.61"))
            db.insert(baseline, false)
            assertTrue(db.markOfflineIfNeeded())

            // The offline marker copies stale READY/GPS/odometer values. The
            // first fresh snapshot must not be compared with that stale point.
            val afterOutage = TelemetrySnapshot(89.9, 10.2, null, true, true, null,
                mapOf("lat" to "55.75", "lon" to "37.61"))
            recorder.record(db, afterOutage, false, System.currentTimeMillis() + 30_000L)
            db.insert(afterOutage, false)
            assertNull(db.activeTrip())

            // A second consecutive online sample can establish movement from
            // the first post-recovery reading, never from the stale marker.
            val resumed = TelemetrySnapshot(89.8, 10.3, null, true, true, null,
                mapOf("lat" to "55.75", "lon" to "37.61"))
            recorder.record(db, resumed, false, System.currentTimeMillis() + 60_000L)
            assertEquals(10.2, db.activeTrip()?.startOdometer ?: -1.0, 0.001)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test fun activeTripIsRestoredAndContinuesAfterDatabaseReopen() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        var db = SnapshotDb.get(context)
        try {
            val firstRecorder = TripRecorder()
            val baseline = TelemetrySnapshot(90.0, 100.0, null, true, true, null,
                mapOf("lat" to "55.75", "lon" to "37.61"))
            db.insert(baseline, false)

            val moving = TelemetrySnapshot(89.9, 100.1, null, true, true, null,
                mapOf("lat" to "55.751", "lon" to "37.61"))
            firstRecorder.record(db, moving, false, System.currentTimeMillis() + 30_000L)
            db.insert(moving, false)
            val originalTripId = db.activeTrip()?.id
            assertNotNull(originalTripId)

            // Simulate process death: the recorder instance is discarded and
            // the SQLite connection is reopened from the same persisted file.
            db.close()
            SnapshotDb.resetForTests()
            db = SnapshotDb.get(context)
            val restoredRecorder = TripRecorder()
            val resumed = TelemetrySnapshot(89.8, 100.2, null, true, true, null,
                mapOf("lat" to "55.752", "lon" to "37.61"))
            restoredRecorder.record(db, resumed, false, System.currentTimeMillis() + 60_000L)
            db.insert(resumed, false)

            val restoredTrip = db.activeTrip()
            assertNotNull(restoredTrip)
            assertEquals(originalTripId, restoredTrip?.id)
            assertEquals("active", restoredTrip?.status)
            assertEquals(100.2, restoredTrip?.endOdometer ?: -1.0, 0.001)
            assertEquals(1, db.recentTrips().count { it.endedAtMs == null })
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test fun resumesSameTripAfterReadyOffAndDelayedChargingSession() {
        val context = RuntimeEnvironment.getApplication()
        val db = SnapshotDb.get(context)
        db.writableDatabase.delete("trips", null, null)
        db.writableDatabase.delete("samples", null, null)
        val recorder = TripRecorder()
        var odo = 100.0
        var soc = 90.0
        var lat = 55.75
        var now = System.currentTimeMillis()

        fun telemetry(ready: Boolean, charging: Boolean = false) = TelemetrySnapshot(
            soc, odo, null, true, ready, null,
            mapOf("lat" to lat.toString(), "lon" to "37.61",
                "isChargingGunInserted" to charging.toString())
        )
        fun sample(ready: Boolean, charging: Boolean = false) {
            val t = telemetry(ready, charging)
            recorder.record(db, t, charging, now)
            db.insert(t, charging)
        }

        // Initial stationary READY snapshot is the movement baseline.
        db.insert(telemetry(ready = true), false)
        now += 30_000
        odo += 0.1
        sample(ready = true)
        val tripId = db.activeTrip()?.id
        assertNotNull(tripId)

        // READY OFF starts the 10-minute grace period.
        now += 30_000
        sample(ready = false)
        assertEquals("waiting_ready_off", db.activeTrip()?.status)

        // Movement returns after eight minutes: it remains the same trip.
        now += 8 * 60_000
        odo += 0.1
        sample(ready = true)
        assertEquals(tripId, db.activeTrip()?.id)
        assertEquals("active", db.activeTrip()?.status)
        assertNull(db.activeTrip()?.readyOffSinceMs)

        // Plug insertion immediately enters charging wait, irrespective of
        // whether energy transfer has actually started.
        now += 30_000
        sample(ready = false, charging = true)
        assertEquals("charging", db.activeTrip()?.status)

        // Unplugging starts the 15-minute resume window.
        now += 60 * 60_000
        sample(ready = false, charging = false)
        assertEquals("waiting_after_charge", db.activeTrip()?.status)

        // READY and movement return within 15 minutes: same trip continues.
        now += 14 * 60_000
        odo += 0.1
        sample(ready = true)
        assertEquals(tripId, db.activeTrip()?.id)
        assertEquals("active", db.activeTrip()?.status)

        // Without charging, READY OFF closes the trip after ten minutes.
        now += 30_000
        sample(ready = false)
        now += 10 * 60_000 + 1
        sample(ready = false)
        assertNull(db.activeTrip())
        val finished = db.recentTrips().single()
        assertEquals(tripId, finished.id)
        assertEquals("completed", finished.status)
        assertNotNull(finished.endedAtMs)

        // GPS-only movement: one displaced snapshot is insufficient; the
        // next consecutive snapshot beyond 500 m confirms the trip start.
        now = System.currentTimeMillis()
        lat = 55.75
        db.insert(telemetry(ready = true), false)
        val gpsBaselineCapturedAt = db.recentTripSamples(1).single().capturedAtMs
        now += 30_000
        lat = 55.755
        sample(ready = true)
        assertNull(db.activeTrip())
        now += 30_000
        sample(ready = true)
        assertNotNull(db.activeTrip())
        assertEquals(100.3, db.activeTrip()?.startOdometer ?: -1.0, 0.001)
        assertEquals(gpsBaselineCapturedAt, db.activeTrip()?.startedAtMs ?: -1L)

        // Finish that trip, then prove that READY OFF and a plugged-in
        // snapshot break the GPS confirmation sequence.
        db.finishTrip(db.activeTrip()!!.id, now)
        lat = 55.755
        now = System.currentTimeMillis()
        db.insert(telemetry(ready = true), false) // new stationary baseline
        lat = 55.760
        now = System.currentTimeMillis()
        sample(ready = true) // first displaced snapshot
        assertNull(db.activeTrip())
        now = System.currentTimeMillis()
        sample(ready = false) // READY OFF breaks the sequence
        now = System.currentTimeMillis()
        sample(ready = true) // cannot combine with the old displaced point
        assertNull(db.activeTrip())
        now = System.currentTimeMillis()
        sample(ready = true, charging = true) // plugged-in snapshot breaks it
        now = System.currentTimeMillis()
        sample(ready = true) // one snapshot after unplug is insufficient
        assertNull(db.activeTrip())
        now = System.currentTimeMillis()
        sample(ready = true) // second consecutive eligible point confirms movement
        assertNotNull(db.activeTrip())
    }
    @Test fun analyticsUseVehicleTimestampAndPersistItsOffset() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        val db = SnapshotDb.get(context)
        try {
            val vehicleTime = "2026-11-30T09:29:13+03:00"
            val snapshot = TelemetrySnapshot(
                92.0, 37_523.0, null, true, true, vehicleTime,
                mapOf("lat" to "55.75", "lon" to "37.61")
            )
            db.insert(snapshot, false)

            val expected = java.time.Instant.parse("2026-11-30T06:29:13Z").toEpochMilli()
            assertEquals(expected, db.recentSamples(1).single().capturedAtMillis)
            assertEquals("+03:00", db.tripHistorySamples(1).single().timeZoneId)

            val tripId = db.startTrip(expected, 37_523.0, 92.0, 55.75, 37.61, "+03:00")
            assertEquals("+03:00", db.recentTrips(1).single { it.id == tripId }.timeZoneId)
        } finally {
            db.close()
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

}