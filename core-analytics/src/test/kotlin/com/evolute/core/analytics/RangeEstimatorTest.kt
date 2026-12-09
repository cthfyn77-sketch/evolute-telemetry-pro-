package com.evolute.core.analytics
import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test
class RangeEstimatorTest {
 @Test fun usesOemUntilThreeValidSocChanges(){ val xs=(1..2).map{RangeInterval(1.0,0.5,DataQualityStatus.VALID)}; val r=RangeEstimator().estimate(80.0,xs,250.0); assertEquals("OEM_REMAINS_MILEAGE",r.source); assertEquals(250.0,r.rangeKm!!,0.0) }
 @Test fun usesCoreAfterThreeValidSocChanges(){ val xs=(1..5).map{RangeInterval(1.0,0.5,DataQualityStatus.VALID)}; val r=RangeEstimator().estimate(80.0,xs,250.0); assertEquals(3,r.validIntervalCount); assertEquals("CORE_RANGE_ESTIMATOR_3_SOC_CHANGES",r.source) }
 @Test fun chargingAndGapsDoNotCountTowardThreeChanges(){ val xs=(1..5).map{RangeInterval(1.0,0.5,DataQualityStatus.VALID,containsCharging=it==1,telemetryGap=it==2)}; val r=RangeEstimator().estimate(80.0,xs,250.0); assertEquals(3,r.validIntervalCount); assertEquals("CORE_RANGE_ESTIMATOR_3_SOC_CHANGES",r.source) }
}