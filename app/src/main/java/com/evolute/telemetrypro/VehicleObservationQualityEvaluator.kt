package com.evolute.telemetrypro
import com.evolute.core.collection.ObservationQualityEvaluator
import com.evolute.core.contracts.*
import java.time.Instant
class VehicleObservationQualityEvaluator:ObservationQualityEvaluator {
 override fun assess(observation:RawObservation):DataQualityAssessment {
  val soc=observation.values["soc"]?.toDoubleOrNull()
  val odometer=observation.values["odometer"]?.toDoubleOrNull()
  val socStatus=if(soc!=null && soc.isFinite() && soc in 0.0..100.0) DataQualityStatus.VALID else DataQualityStatus.INVALID
  val odoStatus=if(odometer!=null && odometer.isFinite() && odometer>=0.0) DataQualityStatus.VALID else DataQualityStatus.INVALID
  val online=observation.values["online"]=="true"
  val reasons=buildSet { if(socStatus!=DataQualityStatus.VALID)add("SOC_OUT_OF_RANGE_OR_MISSING");if(odoStatus!=DataQualityStatus.VALID)add("ODOMETER_OUT_OF_RANGE_OR_MISSING");if(!online)add("VEHICLE_OFFLINE") }
  val status=when { socStatus==DataQualityStatus.INVALID || odoStatus==DataQualityStatus.INVALID->DataQualityStatus.INVALID;!online->DataQualityStatus.SUSPECT;else->DataQualityStatus.VALID }
  return DataQualityAssessment(observation.observationId,status,Instant.now(),reasons,mapOf("soc" to socStatus,"odometer" to odoStatus))
 }
}
