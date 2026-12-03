package com.evolute.telemetrypro.data

/** One flattened sensor value from one locally stored telemetry snapshot. */
data class SensorDiagnosticPoint(
    val capturedAtMs: Long,
    val socPercent: Double,
    val odometerKm: Double,
    val online: Boolean,
    val ready: Boolean?,
    val charging: Boolean,
    val sensorKey: String,
    val sensorValue: String
)
