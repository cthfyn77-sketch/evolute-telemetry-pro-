package com.evolute.telemetrypro.data
import org.junit.Assert.*
import org.junit.Test
class RangeEstimatorTest {
 @Test fun fallsBackToOemUntilThreeValidSocChanges() {
  val e=RangeEstimator()
  for(i in 0..2)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,i*15_000L))
  val r=e.estimate(76.5,240.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
  assertEquals(240.0,r.rangeKm,0.0001)
 }
 @Test fun calculatesFromThreeActualSocChanges() {
  val e=RangeEstimator()
  for(i in 0..3)e.add(RangeEstimator.Sample(100.0+i,80.0-i*0.5,i*15_000L))
  val r=e.estimate(78.5,240.0)!!
  assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES,r.source)
  assertEquals(157.0,r.rangeKm,0.0001)
  assertEquals(3.0,r.distanceWindowKm,0.0001)
 }
 @Test fun doesNotTreatOneLargeJumpAsThreeSocChanges() {
  val e=RangeEstimator()
  e.add(RangeEstimator.Sample(100.0,80.0,0))
  e.add(RangeEstimator.Sample(105.0,77.5,75_000))
  val r=e.estimate(77.5,230.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
 }
 @Test fun countsOdometerAndSocAcrossLongGapWhenSocDoesNotRise() {
  val e=RangeEstimator()
  e.add(RangeEstimator.Sample(100.0,80.0,0L))
  e.add(RangeEstimator.Sample(101.0,79.0,15_000L))
  e.add(RangeEstimator.Sample(101.0,79.0,300_000L,online=false))
  e.add(RangeEstimator.Sample(103.0,78.0,315_000L))
  e.add(RangeEstimator.Sample(104.0,77.0,330_000L))
  e.add(RangeEstimator.Sample(105.0,76.0,345_000L))
  val r=e.estimate(76.0,230.0)!!
  assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES,r.source)
  assertEquals(101.333333, r.rangeKm, 0.001)
  assertEquals(4.0, r.distanceWindowKm, 0.001)
 }

 @Test fun excludesLongGapWhenReconnectSocHasIncreased() {
  val e=RangeEstimator()
  e.add(RangeEstimator.Sample(100.0,80.0,0L))
  e.add(RangeEstimator.Sample(101.0,79.0,15_000L))
  e.add(RangeEstimator.Sample(101.0,79.0,300_000L,online=false))
  e.add(RangeEstimator.Sample(103.0,80.0,315_000L))
  e.add(RangeEstimator.Sample(104.0,79.0,330_000L))
  e.add(RangeEstimator.Sample(105.0,78.0,345_000L))
  val r=e.estimate(78.0,230.0)!!
  assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,r.source)
 }

 @Test fun accumulatesOdometerDistanceAcrossStableSocSamples() {
  val e=RangeEstimator()
  e.add(RangeEstimator.Sample(100.0,80.0,0))
  e.add(RangeEstimator.Sample(101.0,80.0,15_000))
  e.add(RangeEstimator.Sample(102.0,79.5,30_000))
  e.add(RangeEstimator.Sample(103.0,79.5,45_000))
  e.add(RangeEstimator.Sample(104.0,79.0,60_000))
  e.add(RangeEstimator.Sample(105.0,79.0,75_000))
  e.add(RangeEstimator.Sample(106.0,78.5,90_000))
  val r=e.estimate(78.5,240.0)!!
  assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_3_SOC_CHANGES,r.source)
  assertEquals(314.0,r.rangeKm,0.0001)
  assertEquals(6.0,r.distanceWindowKm,0.0001)
 }

}