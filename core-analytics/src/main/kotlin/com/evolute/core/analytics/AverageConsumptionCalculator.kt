package com.evolute.core.analytics
import com.evolute.core.contracts.DataQualityStatus
import java.time.Instant

enum class EnergyProvenance { MEASURED, ESTIMATED, MIXED }
data class CompletedTripEnergy(val tripId:String,val completed:Boolean,val distanceKm:Double?,val energyKwh:Double?,val quality:DataQualityStatus,val energyEstimated:Boolean)
data class AverageConsumptionResult(val kwhPer100Km:Double?,val includedTripCount:Int,val totalDistanceKm:Double,val totalEnergyKwh:Double,val provenance:EnergyProvenance?,val calculatedAtUtc:Instant)

class AverageConsumptionCalculator(private val windowSize:Int=20,private val clock:()->Instant=Instant::now) {
 fun calculate(trips:List<CompletedTripEnergy>):AverageConsumptionResult {
  val valid=trips.filter { it.completed && it.quality==DataQualityStatus.VALID && it.distanceKm!=null && it.distanceKm.isFinite() && it.distanceKm>0.0 && it.energyKwh!=null && it.energyKwh.isFinite() && it.energyKwh>=0.0 }.takeLast(windowSize)
  val distance=valid.sumOf{it.distanceKm!!}
  val energy=valid.sumOf{it.energyKwh!!}
  val provenance=when {
   valid.isEmpty()->null
   valid.all{!it.energyEstimated}->EnergyProvenance.MEASURED
   valid.all{it.energyEstimated}->EnergyProvenance.ESTIMATED
   else->EnergyProvenance.MIXED
  }
  return AverageConsumptionResult(if(distance>0.0) energy/distance*100.0 else null,valid.size,distance,energy,provenance,clock())
 }
 fun estimateEnergyFromSoc(socDropPercent:Double,nominalCapacityKwh:Double=52.0):Double? =
  if(socDropPercent.isFinite() && socDropPercent in 0.0..100.0) nominalCapacityKwh*socDropPercent/100.0 else null
}
