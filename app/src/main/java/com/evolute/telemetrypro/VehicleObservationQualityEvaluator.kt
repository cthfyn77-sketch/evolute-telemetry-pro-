package com.evolute.telemetrypro

import com.evolute.core.collection.ObservationQualityEvaluator
import com.evolute.core.contracts.*
import com.evolute.telemetrypro.data.VehicleStatusResolver
import com.evolute.telemetrypro.data.BatteryTemperatureParser
import com.evolute.telemetrypro.data.OutsideTemperatureParser
import org.json.JSONObject
import java.time.Instant

class VehicleObservationQualityEvaluator : ObservationQualityEvaluator {
    override fun assess(observation: RawObservation): DataQualityAssessment {
        val soc = observation.values["soc"]?.toDoubleOrNull()
        val odometer = observation.values["odometer"]?.toDoubleOrNull()
        val socStatus = when {
            soc == null -> DataQualityStatus.MISSING
            soc.isFinite() && soc in 0.0..100.0 -> DataQualityStatus.VALID
            else -> DataQualityStatus.INVALID
        }
        val odoStatus = when {
            odometer == null -> DataQualityStatus.MISSING
            odometer.isFinite() && odometer >= 0.0 -> DataQualityStatus.VALID
            else -> DataQualityStatus.INVALID
        }
        val stockRange = observation.values["stock_range"]?.toDoubleOrNull()
        val stockRangeStatus = when {
            stockRange == null -> DataQualityStatus.MISSING
            stockRange.isFinite() && stockRange in 0.0..1000.0 -> DataQualityStatus.VALID
            else -> DataQualityStatus.INVALID
        }
        val online = observation.values["online"] == "true"
        val sensors = runCatching {
            val root = JSONObject(observation.payloadJson)
            val sensorObject = root.optJSONObject("sensors") ?: root
            buildMap {
                val keys = sensorObject.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = sensorObject.opt(key)
                    put(key, if (value is JSONObject || value is org.json.JSONArray) value.toString() else value?.toString().orEmpty())
                }
            }
        }.getOrDefault(emptyMap())
        val batteryTemperature = BatteryTemperatureParser.parseUnbounded(sensors)
        val batteryTemperatureStatus = when {
            batteryTemperature == null -> DataQualityStatus.MISSING
            batteryTemperature in -50.0..100.0 -> DataQualityStatus.VALID
            else -> DataQualityStatus.INVALID
        }
        val outsideTemperature = OutsideTemperatureParser.parseUnbounded(observation.payloadJson)
        val outsideTemperatureStatus = when {
            outsideTemperature == null -> DataQualityStatus.MISSING
            outsideTemperature.isFinite() && outsideTemperature in -80.0..80.0 -> DataQualityStatus.VALID
            else -> DataQualityStatus.INVALID
        }
        val lifecycleEvidenceAvailable =
            VehicleStatusResolver.ignitionOn(sensors) != null &&
            VehicleStatusResolver.parked(sensors) != null
        val reasons = buildSet {
            if (socStatus != DataQualityStatus.VALID) add("SOC_OUT_OF_RANGE_OR_MISSING")
            if (odoStatus != DataQualityStatus.VALID) add("ODOMETER_OUT_OF_RANGE_OR_MISSING")
            if (!online) add("VEHICLE_OFFLINE")
            if (!lifecycleEvidenceAvailable) add("VEHICLE_LIFECYCLE_SIGNALS_UNKNOWN")
        }
        val status = when {
            !online -> DataQualityStatus.SUSPECT
            socStatus != DataQualityStatus.VALID || odoStatus != DataQualityStatus.VALID ->
                if (lifecycleEvidenceAvailable) DataQualityStatus.SUSPECT else DataQualityStatus.INVALID
            else -> DataQualityStatus.VALID
        }
        return DataQualityAssessment(
            observation.observationId,
            status,
            Instant.now(),
            reasons,
            mapOf(
                "soc" to socStatus,
                "odometer" to odoStatus,
                "stock_range" to stockRangeStatus,
                "battery_temperature" to batteryTemperatureStatus,
                "outside_temperature" to outsideTemperatureStatus
            )
        )
    }
}
