package com.evolute.telemetrypro.data

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.evolute.core.contracts.TripRecord
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnapshotBackupManagerTest {
    private lateinit var context: Context
    private lateinit var database: SnapshotDb

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        database = SnapshotDb.get(context)
    }

    @After fun tearDown() {
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        File(context.cacheDir, "evolute-backup-test.zip").delete()
        File(context.cacheDir, "evolute-backup-broken.zip").delete()
    }

    private fun trip(id: String) = TripRecord(
        tripId = id,
        startedAtUtc = Instant.parse("2026-12-09T10:00:00Z"),
        endedAtUtc = null,
        startOdometerKm = 100.0,
        endOdometerKm = null,
        startSocPercent = 80.0,
        endSocPercent = null,
        status = "ACTIVE"
    )

    @Test fun backupAndRestoreRoundTripRestoresVerifiedDatabase() {
        database.saveTrip(trip("trip-before"))
        val backup = File(context.cacheDir, "evolute-backup-test.zip")
        val manager = SnapshotBackupManager(context) { Instant.parse("2026-12-09T15:00:00Z") }
        val created = manager.createBackup(backup)
        assertTrue(created.reasonCode, created.success)
        assertEquals(SnapshotDb.SCHEMA_VERSION, created.schemaVersion)

        SnapshotDb.get(context).saveTrip(trip("trip-after"))
        assertEquals(2, SnapshotDb.get(context).loadTrips().size)

        val restored = manager.restoreBackup(backup)
        assertTrue(restored.reasonCode, restored.success)
        val trips = SnapshotDb.get(context).loadTrips()
        assertEquals(listOf("trip-before"), trips.map { it.tripId })
    }

    @Test fun corruptOrInterruptedArchiveLeavesOriginalDatabaseUntouched() {
        database.saveTrip(trip("preserve-me"))
        val broken = File(context.cacheDir, "evolute-backup-broken.zip")
        broken.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        val result = SnapshotBackupManager(context).restoreBackup(broken)
        assertFalse(result.success)
        assertEquals(listOf("preserve-me"), SnapshotDb.get(context).loadTrips().map { it.tripId })
    }
}
