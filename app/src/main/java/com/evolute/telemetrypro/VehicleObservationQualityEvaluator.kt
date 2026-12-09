package com.evolute.telemetrypro

import com.evolute.core.collection.ObservationQualityEvaluator
import com.evolute.core.contracts.*
import com.evolute.telemetrypro.data.VehicleStatusResolver
import org.json.JSONObject
import java.time.Instant

class VehicleObservationQualityEvaluator : ObservationQualityEvaluator {
    override fun assess(observation: RawObservation): DataQualityAssessment {
        val soc = observation.values["soc"]?.toDoubleOrNull()
        val odometer = observation.values["odometer"]?.toDoubleOrNull()
        val socStatus = if (soc != null && soc.isFinite() && soc in 0.0..100.0) {
            DataQualityStatus.VALID
        } else DataQualityStatus.INVALID
        val odoStatus = if (odometer != null && odometer.isFinite() && odometer >= 0.0) {
            DataQualityStatus.VALID
        } else DataQualityStatus.INVALID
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
            socStatus == DataQualityStatus.INVALID || odoStatus == DataQualityStatus.INVALID ->
                if (lifecycleEvidenceAvailable) DataQualityStatus.SUSPECT else DataQualityStatus.INVALID
            else -> DataQualityStatus.VALID
        }
        return DataQualityAssessment(
            observation.observationId,
            status,
            Instant.now(),
            reasons,
            mapOf("soc" to socStatus, "odometer" to odoStatus)
        )
    }
}
