package com.evolute.telemetrypro

import com.evolute.core.contracts.DataQualityStatus
import com.evolute.core.contracts.RawObservation
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Test
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VehicleObservationQualityEvaluatorTest {
    @Test
    fun assessesAllDashboardFieldsIndependently() {
        val captured = Instant.parse("2026-12-10T08:00:00Z")
        val observation = RawObservation(
            observationId = "quality-fields-1",
            sourceId = "evaassist",
            schemaVersion = "1",
            measuredAtUtc = captured,
            capturedAtUtc = captured,
            storedAtUtc = captured,
            values = mapOf(
                "soc" to "82",
                "odometer" to "300.5",
                "stock_range" to "220",
                "online" to "true"
            ),
            payloadDigest = "test-digest",
            payloadJson = """{"sensors":{"batteryTemp":"28.5","outsideTemp":"12.0°C","isIgnitionOn":true,"isParkedOn":true}}"""
        )

        val assessment = VehicleObservationQualityEvaluator().assess(observation)

        assertEquals(DataQualityStatus.VALID, assessment.fieldStatuses["soc"])
        assertEquals(DataQualityStatus.VALID, assessment.fieldStatuses["odometer"])
        assertEquals(DataQualityStatus.VALID, assessment.fieldStatuses["stock_range"])
        assertEquals(DataQualityStatus.VALID, assessment.fieldStatuses["battery_temperature"])
        assertEquals(DataQualityStatus.VALID, assessment.fieldStatuses["outside_temperature"])
    }

    @Test
    fun missingAndOutOfRangeDashboardFieldsAreNotReportedValid() {
        val captured = Instant.parse("2026-12-10T08:00:00Z")
        val observation = RawObservation(
            observationId = "quality-fields-2",
            sourceId = "evaassist",
            schemaVersion = "1",
            measuredAtUtc = captured,
            capturedAtUtc = captured,
            storedAtUtc = captured,
            values = mapOf("soc" to "120", "odometer" to "-1", "online" to "true"),
            payloadDigest = "test-digest",
            payloadJson = """{"sensors":{"batteryTemp":"999","outsideTemp":"-100","isIgnitionOn":true,"isParkedOn":true}}"""
        )

        val assessment = VehicleObservationQualityEvaluator().assess(observation)

        assertEquals(DataQualityStatus.INVALID, assessment.fieldStatuses["soc"])
        assertEquals(DataQualityStatus.INVALID, assessment.fieldStatuses["odometer"])
        assertEquals(DataQualityStatus.MISSING, assessment.fieldStatuses["stock_range"])
        assertEquals(DataQualityStatus.INVALID, assessment.fieldStatuses["battery_temperature"])
        assertEquals(DataQualityStatus.INVALID, assessment.fieldStatuses["outside_temperature"])
    }

    @Test
    fun missingMandatoryValuesAreMissingNotInvalid() {
        val captured = Instant.parse("2026-12-10T08:00:00Z")
        val observation = RawObservation(
            observationId = "quality-fields-missing",
            sourceId = "evaassist",
            schemaVersion = "1",
            measuredAtUtc = captured,
            capturedAtUtc = captured,
            storedAtUtc = captured,
            values = mapOf("soc" to "", "odometer" to "", "online" to "true"),
            payloadDigest = "test-digest",
            payloadJson = """{"sensors":{"isIgnitionOn":true,"isParkedOn":true}}"""
        )

        val assessment = VehicleObservationQualityEvaluator().assess(observation)

        assertEquals(DataQualityStatus.MISSING, assessment.fieldStatuses["soc"])
        assertEquals(DataQualityStatus.MISSING, assessment.fieldStatuses["odometer"])
        assertEquals(DataQualityStatus.SUSPECT, assessment.status)
    }


    @Test
    fun nonFiniteTemperatureMeasurementsAreInvalidRatherThanMissing() {
        val captured = Instant.parse("2026-12-10T08:00:00Z")
        val observation = RawObservation(
            observationId = "quality-fields-non-finite",
            sourceId = "evaassist",
            schemaVersion = "1",
            measuredAtUtc = captured,
            capturedAtUtc = captured,
            storedAtUtc = captured,
            values = mapOf(
                "soc" to "82",
                "odometer" to "300",
                "stock_range" to "220",
                "online" to "true"
            ),
            payloadDigest = "test-digest",
            payloadJson = """{"sensors":{"batteryTemp":"NaN","outsideTemp":"NaN","isIgnitionOn":true,"isParkedOn":true}}"""
        )

        val assessment = VehicleObservationQualityEvaluator().assess(observation)

        assertEquals(DataQualityStatus.INVALID, assessment.fieldStatuses["battery_temperature"])
        assertEquals(DataQualityStatus.INVALID, assessment.fieldStatuses["outside_temperature"])
    }

}
