package com.evolute.telemetrypro.data
import com.evolute.core.analytics.RangeEstimator as CoreRangeEstimator
import com.evolute.core.contracts.DataQualityStatus
import com.evolute.core.contracts.RangeInterval
import java.time.Instant
import kotlin.math.abs
class RangeEstimator {
 data class Sample(val odometerKm:Double,val socPercent:Double,val capturedAtMillis:Long,val charging:Boolean=false,val online:Boolean=true,val apiUpdatedAt:String?=null)
 data class Estimate(val rangeKm:Double,val socPer100Km:Double?,val distanceWindowKm:Double,val source:Source)
 enum class Source { OEM_REMAINS_MILEAGE, CORE_RANGE_ESTIMATOR_3_SOC_CHANGES }
 private val samples=ArrayList<Sample>()
 private val maxSamples=20_000
 private val core=CoreRangeEstimator(requiredIntervals=3,maxSocDropPerKmPercent=20.0)
 @Synchronized fun add(sample:Sample) {
  if(!sample.odometerKm.isFinite() || !sample.socPercent.isFinite() || sample.socPercent !in 0.0..100.0 || sample.odometerKm<0.0)return
  val last=samples.lastOrNull()
  if(last!=null && sample.capturedAtMillis<=last.capturedAtMillis)return
  if(sample.online && !sample.apiUpdatedAt.isNullOrBlank()) {
   val previous=samples.asReversed().firstOrNull{it.online}?.apiUpdatedAt
   if(previous==sample.apiUpdatedAt)return
   val p=previous?.let{runCatching{Instant.parse(it)}.getOrNull()}
   val n=runCatching{Instant.parse(sample.apiUpdatedAt)}.getOrNull()
   if(p!=null && n!=null && !n.isAfter(p))return
  }
  samples.add(sample);if(samples.size>maxSamples)samples.removeAt(0)
 }
 @Synchronized fun estimate(remainingSocPercent:Double,oemRangeKm:Double?):Estimate? {
  if(!remainingSocPercent.isFinite() || remainingSocPercent !in 0.0..100.0)return null
  val intervals=buildList {
   for(i in 1 until samples.size) {
    val p=samples[i-1];val n=samples[i]
    val distance=n.odometerKm-p.odometerKm
    val drop=p.socPercent-n.socPercent
    val charging=p.charging || n.charging
    val rollback=distance<0.0
    val stationary=distance==0.0 && drop>0.0
    val offline=!p.online || !n.online
    val elapsed=n.capturedAtMillis-p.capturedAtMillis
    val telemetryGap=elapsed>90_000L
    val valid=abs(distance-1.0)<0.0001 && drop>0.0 && drop<=20.0 && !charging && !rollback && !stationary && !offline && !telemetryGap && elapsed>0L
    add(RangeInterval(distance,drop,if(valid)DataQualityStatus.VALID else DataQualityStatus.SUSPECT,charging,rollback,telemetryGap,stationary))
   }
  }
  val result=core.estimate(remainingSocPercent,intervals,oemRangeKm?.takeIf{it.isFinite() && it>=0.0})
  val range=result.rangeKm?:return null
  return if(result.source=="OEM_REMAINS_MILEAGE") Estimate(range,null,0.0,Source.OEM_REMAINS_MILEAGE)
  else {
   val valid=intervals.filter{it.quality==DataQualityStatus.VALID}.takeLast(3)
   val mean=valid.sumOf{it.socDropPercent}/valid.size
   Estimate(range,mean*100.0,valid.sumOf{it.distanceKm},Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES)
  }
 }
 @Synchronized fun clear(){samples.clear()}
}
