package com.evolute.core.presentation
import com.evolute.core.contracts.FreshnessStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
class FreshnessEvaluatorTest {
 @Test fun uses45And180SecondBoundaries(){ val now=Instant.EPOCH; val e=FreshnessEvaluator(); assertEquals(FreshnessStatus.FRESH,e.evaluate(now.minusSeconds(45),now)); assertEquals(FreshnessStatus.STALE,e.evaluate(now.minusSeconds(46),now)); assertEquals(FreshnessStatus.STALE,e.evaluate(now.minusSeconds(180),now)); assertEquals(FreshnessStatus.TOO_OLD,e.evaluate(now.minusSeconds(181),now)); assertEquals(FreshnessStatus.UNKNOWN,e.evaluate(null,now)) }
}
