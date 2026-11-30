package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RangeSocResolverTest {
    private fun sample(soc: Double, minute: Int, online: Boolean = true) =
        RangeEstimator.Sample(100.0 + minute, soc, minute * 60_000L, online = online)

    @Test
    fun newestOnlineSnapshotHasPriority() {
        val latest = TelemetrySnapshot(61.0, 100.0, null, true, null, null, emptyMap())
        assertEquals(61.0, RangeSocResolver.resolve(latest, listOf(sample(70.0, 1)))!!, 0.0)
    }

    @Test
    fun usesNewestOnlineHistoryBeforeOfflineLatestSnapshot() {
        val latest = TelemetrySnapshot(40.0, 100.0, null, false, null, null, emptyMap())
        val history = listOf(sample(75.0, 1), sample(68.0, 2), sample(55.0, 3, false))
        assertEquals(68.0, RangeSocResolver.resolve(latest, history)!!, 0.0)
    }

    @Test
    fun fallsBackToLatestPersistedSocWhenNoOnlineHistoryExists() {
        val latest = TelemetrySnapshot(42.0, 100.0, null, false, null, null, emptyMap())
        val history = listOf(sample(55.0, 1, false), sample(49.0, 2, false))
        assertEquals(42.0, RangeSocResolver.resolve(latest, history)!!, 0.0)
    }

    @Test
    fun returnsNullOnlyWhenNoValidSocExists() {
        val latest = TelemetrySnapshot(Double.NaN, 100.0, null, false, null, null, emptyMap())
        assertNull(RangeSocResolver.resolve(latest, listOf(sample(101.0, 1, false))))
    }
}
