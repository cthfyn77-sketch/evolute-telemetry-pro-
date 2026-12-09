package com.evolute.telemetrypro.data
import org.junit.Assert.*
import org.junit.Test
class RangeEstimatorTest {
 @Test fun fallsBackToOemUntilEightValidSocChanges() {
  val e=RangeEstimator()
  for(i in 0..7)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,i*15_000L))
  val r=e.estimate(76.5,240.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
  assertEquals(240.0,r.rangeKm,0.0001)
 }
 @Test fun calculatesFromEightActualOneKmSocChanges() {
  val e=RangeEstimator()
  for(i in 0..8)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,i*15_000L))
  val r=e.estimate(76.0,240.0)!!
  assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_8_SOC_CHANGES,r.source)
  assertEquals(152.0,r.rangeKm,0.0001)
  assertEquals(8.0,r.distanceWindowKm,0.0001)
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
  for(i in 0..8)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,if(i<7)i*15_000L else 300_000L+(i-7)*15_000L))
  val r=e.estimate(78.0,230.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
 }
}