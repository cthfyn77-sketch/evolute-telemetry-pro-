package com.evolute.core.collection

enum class PollingFailureCategory {
 CONNECTION, SERVER, OFFLINE, AUTHENTICATION, INVALID_DATA, RATE_LIMITED
}

/**
 * Adaptive retry policy owned by Collection Manager.
 * Defaults: 15s normal interval, transient-error backoff 30/60/120/240/300s,
 * and a 5-minute ceiling. Backoff steps are configuration defaults, not API guarantees.
 */
class AdaptivePollingPolicy(
 val normalIntervalMs:Long=15_000,
 val minimumRetryMs:Long=5_000,
 val maximumRetryMs:Long=300_000,
 private val transientMultiplier:Long=2
) {
 private var transientFailureCount=0
 @Synchronized fun onSuccess():Long { transientFailureCount=0; return normalIntervalMs }
 @Synchronized fun onFailure(category:PollingFailureCategory,retryAfterMs:Long?=null):Long? {
  return when(category) {
   PollingFailureCategory.AUTHENTICATION -> null
   PollingFailureCategory.INVALID_DATA -> normalIntervalMs
   PollingFailureCategory.RATE_LIMITED -> (retryAfterMs ?: 60_000L).coerceIn(minimumRetryMs,maximumRetryMs)
   PollingFailureCategory.CONNECTION,PollingFailureCategory.SERVER,PollingFailureCategory.OFFLINE -> {
    transientFailureCount=(transientFailureCount+1).coerceAtMost(30)
    var delay=normalIntervalMs
    repeat(transientFailureCount){ delay=if(delay>maximumRetryMs/transientMultiplier) maximumRetryMs else delay*transientMultiplier }
    delay.coerceIn(minimumRetryMs,maximumRetryMs)
   }
  }
 }
}
