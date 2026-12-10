package com.evolute.telemetrypro.data

import android.content.Context
import com.evolute.core.contracts.TripRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalHistoryBackupStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        context.getSharedPreferences("external_history_backup", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        context.getSharedPreferences("external_history_backup", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun freshDatabaseWithoutSelectedFolderReportsMissingFolder() {
        val result = ExternalHistoryBackupStore.restoreLatestIfDatabaseEmpty(
            context, SnapshotBackupManager(context)
        )

        assertEquals("BACKUP_FOLDER_NOT_SELECTED", result?.reasonCode)
        assertEquals(false, result?.success)
    }

    @Test
    fun populatedLocalHistoryIsNeverOverwrittenByFolderSelection() {
        val trip = TripRecord(
            tripId = "keep-local",
            startedAtUtc = Instant.parse("2026-12-10T08:00:00Z"),
            endedAtUtc = null,
            startOdometerKm = 100.0,
            endOdometerKm = null,
            startSocPercent = 80.0,
            endSocPercent = null,
            status = "ACTIVE"
        )
        SnapshotDb.get(context).saveTrip(trip)

        val result = ExternalHistoryBackupStore.restoreLatestIfDatabaseEmpty(
            context, SnapshotBackupManager(context)
        )

        assertNull(result)
        assertEquals(listOf("keep-local"), SnapshotDb.get(context).loadTrips().map { it.tripId })
    }
}
