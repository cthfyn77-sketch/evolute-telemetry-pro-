package com.evolute.core.analytics
import com.evolute.core.contracts.*
import java.time.Instant
class RangeEstimator(private val requiredIntervals:Int=3,private val maxSocDropPerKmPercent:Double=20.0,private val clock:()->Instant=Instant::now) {
 fun estimate(currentSocPercent:Double,intervals:List<RangeInterval>,oemRangeKm:Double?):RangeEstimate {
  val valid=intervals.filter { it.distanceKm==1.0 && it.socDropPercent>0.0 && it.socDropPercent<=maxSocDropPerKmPercent && it.quality==DataQualityStatus.VALID && !it.containsCharging && !it.odometerRollback && !it.telemetryGap && !it.stationarySocDrop }.takeLast(requiredIntervals)
  if(valid.size<requiredIntervals) return RangeEstimate(oemRangeKm,"OEM_REMAINS_MILEAGE",valid.size,clock(),if(oemRangeKm==null) DataQualityStatus.MISSING else DataQualityStatus.VALID)
  val mean=valid.sumOf{it.socDropPercent}/valid.size
  if(mean<=0.0 || currentSocPercent !in 0.0..100.0) return RangeEstimate(null,"CORE_RANGE_ESTIMATOR",valid.size,clock(),DataQualityStatus.INVALID)
  return RangeEstimate(currentSocPercent/mean,"CORE_RANGE_ESTIMATOR_3_SOC_CHANGES",valid.size,clock(),DataQualityStatus.VALID)
 }
 fun estimateEnergyKwh(socDropPercent:Double,nominalCapacityKwh:Double=52.0):Double? = if(socDropPercent in 0.0..100.0) nominalCapacityKwh*socDropPercent/100.0 else null
}
