package com.evolute.core.collection
import org.junit.Assert.*
import org.junit.Test
class AdaptivePollingPolicyTest {
 @Test fun transientErrorsBackOffToFiveMinuteCapAndSuccessResets() {
  val p=AdaptivePollingPolicy()
  assertEquals(30_000L,p.onFailure(PollingFailureCategory.CONNECTION))
  assertEquals(60_000L,p.onFailure(PollingFailureCategory.SERVER))
  assertEquals(120_000L,p.onFailure(PollingFailureCategory.OFFLINE))
  assertEquals(240_000L,p.onFailure(PollingFailureCategory.CONNECTION))
  assertEquals(300_000L,p.onFailure(PollingFailureCategory.CONNECTION))
  assertEquals(15_000L,p.onSuccess())
  assertEquals(30_000L,p.onFailure(PollingFailureCategory.CONNECTION))
 }
 @Test fun authFailurePausesAndInvalidDataDoesNotBackOff() {
  val p=AdaptivePollingPolicy()
  assertNull(p.onFailure(PollingFailureCategory.AUTHENTICATION))
  assertEquals(15_000L,p.onFailure(PollingFailureCategory.INVALID_DATA))
  assertEquals(60_000L,p.onFailure(PollingFailureCategory.RATE_LIMITED))
 }
}
