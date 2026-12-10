package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UpdateInstallStatePersistenceTest {
    private val version = "0.4.3-test"
    private val digest = "a".repeat(64)

    @Test
    fun applyingStateSurvivesDatabaseReopenAndAcceptsOnlyMatchingTerminalResultOnce() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        try {
            val first = SnapshotDb.get(context)
            assertTrue(first.saveUpdateInstallState(version, digest, "APPLYING"))
            assertFalse("A second APPLYING transition must not replace an in-flight install",
                first.saveUpdateInstallState(version, digest, "APPLYING"))

            SnapshotDb.resetForTests()
            val reopened = SnapshotDb.get(context)
            val restored = reopened.updateInstallState(version)
            assertNotNull(restored)
            assertEquals("APPLYING", restored!!.state)
            assertEquals(digest, restored.packageDigest)

            assertFalse("A callback for another package digest must be rejected",
                reopened.saveUpdateInstallState(version, "b".repeat(64), "APPLIED"))
            assertTrue(reopened.saveUpdateInstallState(version, digest, "APPLIED"))
            assertEquals("APPLIED", reopened.updateInstallState(version)!!.state)

            assertFalse("Duplicate terminal callbacks must not change the completed result",
                reopened.saveUpdateInstallState(version, digest, "REJECTED"))
            assertEquals("APPLIED", reopened.updateInstallState(version)!!.state)
            assertTrue("Install transitions must remain in the append-only audit chain",
                reopened.verifyAuditIntegrity())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }

    @Test
    fun terminalStateCannotBeWrittenWithoutApplyingState() {
        val context = RuntimeEnvironment.getApplication()
        SnapshotDb.resetForTests()
        context.deleteDatabase("evolute_telemetry_pro.sqlite")
        try {
            val db = SnapshotDb.get(context)
            assertFalse(db.saveUpdateInstallState(version, digest, "APPLIED"))
            assertFalse(db.saveUpdateInstallState(version, digest, "REJECTED"))
            assertEquals(null, db.updateInstallState(version))
            assertTrue(db.verifyAuditIntegrity())
        } finally {
            SnapshotDb.resetForTests()
            context.deleteDatabase("evolute_telemetry_pro.sqlite")
        }
    }
}
