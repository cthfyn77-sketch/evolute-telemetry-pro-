package com.evolute.core.diagnostics

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DiagnosticFindingTest {
    private val now = Instant.parse("2026-12-09T14:00:00Z")

    private fun input(
        state: String = "READY",
        restrictions: Set<String> = emptySet(),
        components: List<DiagnosticComponentStatus> = emptyList(),
        telemetry: TelemetryHealth = TelemetryHealth.HEALTHY
    ) = DiagnosticInput(
        appVersion = "0.4.2",
        databaseSchemaVersion = 6,
        coreLifecycleState = state,
        lifecycleVersion = 3,
        activeRestrictions = restrictions,
        components = components,
        telemetryHealth = telemetry,
        lastSuccessfulCollectionAtUtc = now,
        lastCollectionFailureCode = null,
        generatedAtUtc = now
    )

    @Test fun reportDoesNotExposeMutableFindingOrRestrictionCollections() {
        val restrictions = mutableSetOf("SIGNER_KEY_MISSING")
        val components = mutableListOf(
            DiagnosticComponentStatus("core-data", ComponentHealth.UNAVAILABLE, "DB_OFFLINE")
        )
        val report = DiagnosticAggregator().aggregate(input(
            restrictions = restrictions,
            components = components,
            telemetry = TelemetryHealth.FAILED
        ))
        restrictions.clear()
        components.clear()
        assertEquals(1, report.activeRestrictions.size)
        assertTrue(report.findings.any { it.reasonCode == "DB_OFFLINE" })
        assertTrue(report.findings.any { it.reasonCode == "TELEMETRY_COLLECTION_FAILED" })
    }

    @Test fun blockedCoreProducesCriticalFinding() {
        val report = DiagnosticAggregator().aggregate(input(state = "BLOCKED"))
        assertFalse(report.isHealthy)
        assertEquals(DiagnosticSeverity.CRITICAL, report.findings.single().severity)
    }

    @Test fun restrictionsAndStaleTelemetryAreVisible() {
        val report = DiagnosticAggregator().aggregate(input(
            state = "DEGRADED",
            restrictions = setOf("UPDATE_SIGNER_KEY_NOT_PROVISIONED"),
            telemetry = TelemetryHealth.STALE
        ))
        assertTrue(report.findings.any { it.reasonCode == "UPDATE_SIGNER_KEY_NOT_PROVISIONED" })
        assertTrue(report.findings.any { it.reasonCode == "TELEMETRY_STALE" })
        assertTrue(report.findings.any { it.reasonCode == "CORE_DEGRADED" })
        assertFalse(report.isHealthy)
    }

    @Test fun unavailableComponentRequiresCorrectiveAction() {
        val report = DiagnosticAggregator().aggregate(input(
            components = listOf(DiagnosticComponentStatus("core-data", ComponentHealth.UNAVAILABLE))
        ))
        val finding = report.findings.single()
        assertEquals(DiagnosticSeverity.ERROR, finding.severity)
        assertTrue(finding.correctiveActionRequired)
    }
}
