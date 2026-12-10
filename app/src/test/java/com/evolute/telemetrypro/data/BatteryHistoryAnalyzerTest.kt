package com.evolute.telemetrypro.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BatteryHistoryAnalyzerTest {
    private fun row(second: Int, json: String, soc: Double = 70.0) =
        BatteryHistorySample(java.time.Instant.parse("2026-11-27T12:00:00Z").plusSeconds(second.toLong()).toString(), soc, 100.0, json)

    @Test fun summarizesNestedBatteryMetricsAndSnapshotSoc() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            row(0, """{"battery":{"voltage":350.0,"temperature":24}}""", 80.0),
            row(30, """{"battery":{"voltage":351.0,"temperature":25}}""", 79.0)
        ))
        assertEquals(3, report.metrics.size)
        assertEquals(351.0, report.metrics.single { it.path == "battery.voltage" }.latest, 0.001)
        assertEquals(79.0, report.metrics.single { it.path == "SOC" }.latest, 0.001)
    }

    @Test fun readsExactTwelveVoltBatterySensorKeyFromApiSnapshot() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            row(0, """{"12VBatteryVoltage":"12.4","batteryTemp":"21.5"}"""),
            row(30, """{"12VBatteryVoltage":"12.7","batteryTemp":"22.0"}""")
        ))
        val voltage = report.metrics.single { it.path == "12VBatteryVoltage" }
        assertEquals(12.7, voltage.latest, 0.001)
        assertEquals(12.4, voltage.min, 0.001)
        assertEquals(12.7, voltage.max, 0.001)
        assertEquals(2, voltage.samples)
    }

    @Test fun filtersOnlyAnIsolatedSpikeThatReturnsToBaseline() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            row(0, """{"batteryVoltage":350}"""),
            row(30, """{"batteryVoltage":500}"""),
            row(60, """{"batteryVoltage":351}""")
        ))
        val metric = report.metrics.single { it.path == "batteryVoltage" }
        assertEquals(2, metric.samples)
        assertEquals(351.0, metric.max, 0.001)
        assertEquals(1.0, metric.change, 0.001)
        assertTrue(report.alerts.any { it.contains("одиночный скачок") })
    }

    @Test fun retainsSustainedChangesAndDoesNotBridgeLargeGaps() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            row(0, """{"batteryVoltage":350}"""),
            BatteryHistorySample("2026-11-27T12:10:01Z", 70.0, 100.0, """{"batteryVoltage":420}"""),
            BatteryHistorySample("2026-11-27T12:10:30Z", 70.0, 100.0, """{"batteryVoltage":421}""")
        ))
        val metric = report.metrics.single { it.path == "batteryVoltage" }
        assertEquals(3, metric.samples)
        assertEquals(421.0, metric.latest, 0.001)
        assertEquals(71.0, metric.change, 0.001)
        assertTrue(BatteryHistoryAnalyzer.hasTelemetryGap(metric.points))
        assertTrue(report.alerts.isEmpty())
    }

    @Test fun usesSensorSocWithoutDuplicatingSnapshotSoc() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            row(0, """{"soc":80,"batteryVoltage":350}""", 80.0),
            row(30, """{"soc":79,"batteryVoltage":351}""", 79.0)
        ))
        assertEquals(1, report.metrics.count { it.path.equals("soc", true) })
        assertEquals(2, report.metrics.single { it.path == "soc" }.samples)
    }

    @Test fun reportsZeroNetChangeForSingleTrustedMeasurement() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            row(0, """{"batteryVoltage":350}""")
        ))
        assertEquals(0.0, report.metrics.single { it.path == "batteryVoltage" }.change, 0.001)
    }

    @Test fun ignoresMalformedTimestampsAndInvalidSoc() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            BatteryHistorySample("not-a-date", 70.0, 100.0, """{"batteryVoltage":350}"""),
            BatteryHistorySample("2026-11-27T12:00:30Z", 150.0, 100.0, """{}""")
        ))
        assertTrue(report.metrics.isEmpty())
    }

    @Test fun prioritizesCoreBatteryMetricsBeforeGenericSensors() {
        val report = BatteryHistoryAnalyzer.analyze(listOf(
            row(0, """{"ambientTemp":18,"12VBatteryVoltage":12.4,"batteryCurrent":20,"batteryVoltage":350,"batteryHealth":96,"batteryTemp":24,"soc":80}"""),
            row(30, """{"ambientTemp":19,"12VBatteryVoltage":12.5,"batteryCurrent":21,"batteryVoltage":351,"batteryHealth":96,"batteryTemp":25,"soc":79}""")
        ))
        assertEquals(
            listOf("soc", "batteryTemp", "batteryHealth", "batteryVoltage", "batteryCurrent", "12VBatteryVoltage", "ambientTemp"),
            report.metrics.map { it.path }
        )
    }


    @Test fun reportExposesSelectedCoreBatteryMetricsWithoutUiPathMatching() {
        val report = BatteryHistoryAnalyzer.Report(
            metrics = listOf(
                BatteryHistoryAnalyzer.Metric("batteryTemp", 24.0, 22.0, 24.0, 2, emptyList(), 2.0),
                BatteryHistoryAnalyzer.Metric("12VBatteryVoltage", 12.6, 12.4, 12.6, 2, emptyList(), 0.2),
                BatteryHistoryAnalyzer.Metric("ambientTemp", 19.0, 18.0, 19.0, 2, emptyList(), 1.0)
            ),
            alerts = emptyList()
        )
        assertEquals("batteryTemp", report.tractionBatteryTemperature?.path)
        assertEquals("12VBatteryVoltage", report.auxiliaryBatteryVoltage?.path)
    }

    @Test fun separatesTractionAuxiliaryClimateAndUnknownMetrics() {
        assertEquals(BatteryHistoryAnalyzer.MetricGroup.TRACTION_BATTERY,
            BatteryHistoryAnalyzer.groupForPath("tractionBatteryTemp"))
        assertEquals(BatteryHistoryAnalyzer.MetricGroup.TRACTION_BATTERY,
            BatteryHistoryAnalyzer.groupForPath("batteryVoltage"))
        assertEquals(BatteryHistoryAnalyzer.MetricGroup.AUXILIARY_BATTERY,
            BatteryHistoryAnalyzer.groupForPath("12VBatteryVoltage"))
        assertEquals(BatteryHistoryAnalyzer.MetricGroup.CLIMATE,
            BatteryHistoryAnalyzer.groupForPath("cabinTemperature"))
        assertEquals(BatteryHistoryAnalyzer.MetricGroup.OTHER,
            BatteryHistoryAnalyzer.groupForPath("doorOpenCount"))
    }
}
