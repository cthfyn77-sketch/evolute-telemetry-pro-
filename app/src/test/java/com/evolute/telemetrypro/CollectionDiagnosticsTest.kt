package com.evolute.telemetrypro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CollectionDiagnosticsTest {
    @Test fun recordsOnlySafeStructuredCollectionStatus() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("collection_diagnostics", 0).edit().clear().commit()

        CollectionDiagnostics.record(context, "snapshot saved", true)
        val success = CollectionDiagnostics.snapshot(context)
        assertEquals("SUCCESS", success.lastOutcome)
        assertEquals(1L, success.successCount)
        assertNotNull(success.lastSuccessAtMs)

        CollectionDiagnostics.record(context, "connection unavailable", false)
        val failed = CollectionDiagnostics.snapshot(context)
        assertEquals("FAILURE", failed.lastOutcome)
        assertEquals(1L, failed.failureCount)
        assertEquals(1L, failed.successCount)
        assertNotNull(failed.lastEventAtMs)
    }

    @Test fun persistsOnlySanitizedFailureCodes() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("collection_diagnostics", 0).edit().clear().commit()

        CollectionDiagnostics.record(context, "reauth required", false, "AUTH_REQUIRED")
        assertEquals("AUTH_REQUIRED", CollectionDiagnostics.snapshot(context).lastFailureCode)

        CollectionDiagnostics.record(context, "unsafe detail", false, "token=secret")
        assertEquals("AUTH_REQUIRED", CollectionDiagnostics.snapshot(context).lastFailureCode)
    }

    @Test fun informationalEventsDoNotEraseLastKnownOutcome() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("collection_diagnostics", 0).edit().clear().commit()
        CollectionDiagnostics.record(context, "snapshot saved", true)
        CollectionDiagnostics.record(context, "duplicate skipped", null)
        assertEquals("SUCCESS", CollectionDiagnostics.snapshot(context).lastOutcome)
    }
}
