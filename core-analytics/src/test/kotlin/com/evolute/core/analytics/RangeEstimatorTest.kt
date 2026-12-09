package com.evolute.core.analytics
import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test
class RangeEstimatorTest {
 @Test fun usesOemUntilEightValidIntervals(){ val xs=(1..7).map{RangeInterval(1.0,0.5,DataQualityStatus.VALID)}; val r=RangeEstimator().estimate(80.0,xs,250.0); assertEquals("OEM_REMAINS_MILEAGE",r.source); assertEquals(250.0,r.rangeKm!!,0.0) }
 @Test fun filtersChargingAndGaps(){ val xs=(1..10).map{RangeInterval(1.0,0.5,DataQualityStatus.VALID,containsCharging=it==1,telemetryGap=it==2)}; val r=RangeEstimator().estimate(80.0,xs,250.0); assertEquals(8,r.validIntervalCount); assertEquals("CORE_RANGE_ESTIMATOR_8KM",r.source) }
}
