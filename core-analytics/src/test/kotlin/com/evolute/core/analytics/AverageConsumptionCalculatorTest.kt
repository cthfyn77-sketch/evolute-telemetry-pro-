package com.evolute.core.analytics
import com.evolute.core.contracts.DataQualityStatus
import org.junit.Assert.*
import org.junit.Test
class AverageConsumptionCalculatorTest {
 @Test fun computesWeightedAverageAcrossLastTwentyValidTrips() {
  val trips=listOf(
   CompletedTripEnergy("a",true,10.0,2.0,DataQualityStatus.VALID,false),
   CompletedTripEnergy("b",true,100.0,20.0,DataQualityStatus.VALID,false),
   CompletedTripEnergy("bad",true,0.0,3.0,DataQualityStatus.VALID,false),
   CompletedTripEnergy("missing",true,10.0,null,DataQualityStatus.MISSING,false)
  )
  val r=AverageConsumptionCalculator().calculate(trips)
  assertEquals(2,r.includedTripCount)
  assertEquals(20.0,r.kwhPer100Km!!,0.0001)
  assertEquals(EnergyProvenance.MEASURED,r.provenance)
 }
 @Test fun estimatedEnergyUsesAgreedNominalCapacity() {
  assertEquals(26.0,AverageConsumptionCalculator().estimateEnergyFromSoc(50.0)!!,0.0001)
 }
}
