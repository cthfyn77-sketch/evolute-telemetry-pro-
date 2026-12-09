package com.evolute.telemetrypro.data

import android.content.Context
import com.evolute.core.contracts.TripRecord
import com.evolute.core.contracts.ChargingSessionRecord
import com.evolute.core.contracts.AuditRecord
import com.evolute.core.contracts.CoreResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SnapshotBackupManagerTest {
    private lateinit var context: Context
    private lateinit var database: SnapshotDb

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        database = SnapshotDb.get(context)
    }

    @After fun tearDown() {
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        File(context.cacheDir, "evolute-backup-test.zip").delete()
        File(context.cacheDir, "evolute-backup-broken.zip").delete()
        File(context.cacheDir, "evolute-backup-audit-invalid.zip").delete()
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
        database.saveChargingSession(
            ChargingSessionRecord(
                "charge-before",
                Instant.parse("2026-12-09T14:00:00Z"),
                Instant.parse("2026-12-09T15:00:00Z"),
                Instant.parse("2026-12-09T14:10:00Z"),
                Instant.parse("2026-12-09T14:50:00Z"),
                "COMPLETED",
                28.5,
                32.0
            )
        )
        val audit = AuditRecord(
            auditId = "backup-audit",
            operationId = "backup-operation",
            action = "BACKUP_TEST",
            actorId = "test",
            occurredAtUtc = Instant.parse("2026-12-09T14:30:00Z"),
            outcome = "SUCCESS",
            details = mapOf("scope" to "database")
        )
        assertTrue(database.append(audit) is CoreResult.Success)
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
        val restoredCharge = SnapshotDb.get(context).loadChargingSessions().single()
        assertEquals(28.5, restoredCharge.batteryTemperatureBeforeC!!, 0.001)
        assertEquals(32.0, restoredCharge.batteryTemperatureAfterC!!, 0.001)
        assertEquals(listOf(audit), SnapshotDb.get(context).recordsForOperation("backup-operation"))
        assertTrue(SnapshotDb.get(context).verifyAuditIntegrity())
    }

    @Test fun corruptOrInterruptedArchiveLeavesOriginalDatabaseUntouched() {
        database.saveTrip(trip("preserve-me"))
        val broken = File(context.cacheDir, "evolute-backup-broken.zip")
        broken.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        val result = SnapshotBackupManager(context).restoreBackup(broken)
        assertFalse(result.success)
        assertEquals(listOf("preserve-me"), SnapshotDb.get(context).loadTrips().map { it.tripId })
    }

    @Test fun backupRefusesDatabaseWithBrokenAuditChain() {
        val audit = AuditRecord(
            auditId = "tamper-audit",
            operationId = "tamper-operation",
            action = "TEST",
            actorId = "test",
            occurredAtUtc = Instant.parse("2026-12-09T16:00:00Z"),
            outcome = "SUCCESS"
        )
        assertTrue(database.append(audit) is CoreResult.Success)
        database.writableDatabase.execSQL("DROP TRIGGER IF EXISTS trg_audit_no_update")
        database.writableDatabase.execSQL(
            "UPDATE audit_records SET record_digest='00' WHERE audit_id='tamper-audit'"
        )

        val backup = File(context.cacheDir, "evolute-backup-audit-invalid.zip")
        val result = SnapshotBackupManager(context).createBackup(backup)

        assertFalse(result.success)
        assertEquals("BACKUP_AUDIT_CHAIN_INVALID", result.reasonCode)
        assertFalse(backup.exists())
    }

}
