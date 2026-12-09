package com.evolute.telemetrypro.data
import org.junit.Assert.*
import org.junit.Test
class RangeEstimatorCoreAdapterTest {
 private fun estimate(count:Int,chargingAt:Int?=null,drop:Double=0.5):RangeEstimator.Estimate? {
  val e=RangeEstimator()
  for(i in 0..count)e.add(RangeEstimator.Sample(100.0+i,80.0-i*drop,i*15_000L,charging=i==chargingAt,online=true))
  return e.estimate(80.0-count*drop,250.0)
 }
 @Test fun usesOemUntilEightActualOneKmIntervals(){assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,estimate(7)!!.source)}
 @Test fun usesLastEightValidIntervalsAfterThreshold(){val r=estimate(8)!!;assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_8KM,r.source);assertEquals(152.0,r.rangeKm,0.0001);assertEquals(8.0,r.distanceWindowKm,0.0001)}
 @Test fun chargingIntervalIsExcluded(){assertEquals(RangeEstimator.Source.OEM_REMAINS_MILEAGE,estimate(8,chargingAt=4)!!.source)}
 @Test fun socJumpIntervalIsExcludedWithoutDiscardingFollowingValidIntervals(){
  val e=RangeEstimator()
  e.add(RangeEstimator.Sample(100.0,100.0,0))
  e.add(RangeEstimator.Sample(101.0,79.0,15_000))
  for(i in 2..9)e.add(RangeEstimator.Sample(100.0+i,79.0-(i-1)*0.5,i*15_000L))
  val r=e.estimate(75.0,250.0)!!
  assertEquals(RangeEstimator.Source.CORE_RANGE_ESTIMATOR_8KM,r.source)
  assertEquals(150.0,r.rangeKm,0.0001)
 }
}
