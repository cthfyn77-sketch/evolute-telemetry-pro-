package com.evolute.telemetrypro.data

import com.evolute.core.contracts.ChargingSessionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChargingSessionAnalyzerTest {
    private fun sample(
        time: Long, soc: Double, charging: Boolean, online: Boolean = true
    ) = TripHistorySample(time, 100.0, soc, online, charging)

    @Test fun cableRemovalClosesSessionAndCapturesSocChange() {
        val report = ChargingSessionAnalyzer.analyze(listOf(
            sample(1_000, 30.0, true),
            sample(31_000, 31.0, true),
            sample(61_000, 35.0, false)
        ))
        assertEquals(1, report.sessions.size)
        val session = report.sessions.single()
        assertEquals(ChargingSessionAnalyzer.Status.COMPLETED, session.status)
        assertEquals(30.0, session.startSocPercent!!, 0.0)
        assertEquals(35.0, session.endSocPercent!!, 0.0)
        assertEquals(2, session.sampleCount)
        assertEquals(5.0, report.totalSocIncreasePercent, 0.0)
    }

    @Test fun stillInsertedAtLatestSampleRemainsConnected() {
        val report = ChargingSessionAnalyzer.analyze(listOf(
            sample(1_000, 40.0, true),
            sample(31_000, 42.0, true)
        ))
        assertEquals(ChargingSessionAnalyzer.Status.CONNECTED, report.sessions.single().status)
    }

    @Test fun telemetryGapDoesNotCloseSessionWhileCableRemainsInserted() {
        val report = ChargingSessionAnalyzer.analyze(listOf(
            sample(1_000, 40.0, true),
            sample(31_000, 41.0, true),
            sample(200_000, 45.0, true)
        ))
        assertEquals(1, report.sessions.size)
        assertEquals(ChargingSessionAnalyzer.Status.CONNECTED, report.sessions.single().status)
    }

    @Test fun offlineSampleDoesNotProveCableRemoval() {
        val report = ChargingSessionAnalyzer.analyze(listOf(
            sample(1_000, 40.0, true),
            sample(31_000, 41.0, true),
            sample(61_000, 41.0, false, online = false)
        ))
        assertEquals(ChargingSessionAnalyzer.Status.CONNECTED, report.sessions.single().status)
    }

    @Test fun noCableInsertionDoesNotCreateSession() {
        assertEquals(0, ChargingSessionAnalyzer.analyze(listOf(
            sample(1_000, 40.0, false),
            sample(31_000, 41.0, false)
        )).sessions.size)
    }

    @Test fun duplicateAndInvalidSocSamplesAreFiltered() {
        val report = ChargingSessionAnalyzer.analyze(listOf(
            sample(1_000, 40.0, true),
            sample(1_000, 41.0, true),
            sample(31_000, 120.0, false)
        ))
        assertEquals(1, report.sessions.size)
        assertEquals(1, report.sampleCount)
    }
    @Test fun pollingGapDoesNotSplitCableSession() {
        val report = ChargingSessionAnalyzer.analyze(listOf(
            TripHistorySample(1_000L, 10.0, 40.0, true, true),
            TripHistorySample(10_000_000L, 10.0, 45.0, true, true),
            TripHistorySample(10_030_000L, 10.0, 45.0, true, false)
        ))
        assertEquals(1, report.sessions.size)
        assertEquals(ChargingSessionAnalyzer.Status.COMPLETED, report.sessions.single().status)
        assertEquals(1_000L, report.sessions.single().startedAtMs)
    }

    @Test fun persistedSessionIsVisibleWithoutSocSnapshotsAndIncludesEnergyTemperatureEvidence() {
        val connectedAt = java.time.Instant.parse("2026-12-09T18:00:00Z")
        val disconnectedAt = connectedAt.plusSeconds(600)
        val record = ChargingSessionRecord(
            sessionId = "durable-charge",
            cableConnectedAtUtc = connectedAt,
            cableDisconnectedAtUtc = disconnectedAt,
            firstEnergyAtUtc = connectedAt.plusSeconds(120),
            lastEnergyAtUtc = connectedAt.plusSeconds(540),
            status = "COMPLETED",
            batteryTemperatureBeforeC = 29.5,
            batteryTemperatureAfterC = 33.0
        )

        val report = ChargingSessionAnalyzer.analyze(
            emptyList(), listOf(record), disconnectedAt.toEpochMilli()
        )

        assertEquals(1, report.sessions.size)
        val session = report.sessions.single()
        assertEquals(ChargingSessionAnalyzer.Status.COMPLETED, session.status)
        assertNull(session.startSocPercent)
        assertNull(session.endSocPercent)
        assertEquals(connectedAt.plusSeconds(120).toEpochMilli(), session.firstEnergyAtMs)
        assertEquals(connectedAt.plusSeconds(540).toEpochMilli(), session.lastEnergyAtMs)
        assertEquals(29.5, session.batteryTemperatureBeforeC!!, 0.001)
        assertEquals(33.0, session.batteryTemperatureAfterC!!, 0.001)
    }


    @Test fun activePersistedCableSessionRemainsOpenWithoutSocSnapshots() {
        val connectedAt = java.time.Instant.parse("2026-12-09T19:00:00Z")
        val now = connectedAt.plusSeconds(900)
        val record = ChargingSessionRecord(
            "active-without-soc", connectedAt, null, null, null, "CONNECTED"
        )
        val report = ChargingSessionAnalyzer.analyze(emptyList(), listOf(record), now.toEpochMilli())

        assertEquals(1, report.sessions.size)
        assertEquals(ChargingSessionAnalyzer.Status.CONNECTED, report.sessions.single().status)
        assertEquals(now.toEpochMilli(), report.sessions.single().endedAtMs)
        assertNull(report.sessions.single().startSocPercent)
        assertNull(report.sessions.single().endSocPercent)
    }

}
