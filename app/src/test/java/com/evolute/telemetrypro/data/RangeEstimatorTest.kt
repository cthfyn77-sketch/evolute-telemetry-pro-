package com.evolute.telemetrypro.data
import org.junit.Assert.*
import org.junit.Test
class RangeEstimatorTest {
 @Test fun fallsBackToOemUntilThreeValidSocChanges() {
  val e=RangeEstimator()
  for(i in 0..2)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,i*15_000L))
  val r=e.estimate(78.5,240.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
  assertEquals(240.0,r.rangeKm,0.0001)
 }
 @Test fun calculatesFromThreeActualOneKmSocChanges() {
  val e=RangeEstimator()
  for(i in 0..3)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,i*15_000L))
  val r=e.estimate(78.0,240.0)!!
  assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES,r.source)
  assertEquals(156.0,r.rangeKm,0.0001)
  assertEquals(3.0,r.distanceWindowKm,0.0001)
 }
 @Test fun doesNotInventOneKmIntervalsFromLargerDistanceJump() {
  val e=RangeEstimator()
  e.add(RangeEstimator.Sample(100.0,80.0,0))
  e.add(RangeEstimator.Sample(105.0,77.5,75_000))
  val r=e.estimate(77.5,230.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
 }
 @Test fun excludesOneKmIntervalsAcrossTelemetryGaps() {
  val e=RangeEstimator()
  for(i in 0..3)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,if(i<2)i*15_000L else 300_000L+(i-2)*15_000L))
  val r=e.estimate(78.0,230.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
 }
}