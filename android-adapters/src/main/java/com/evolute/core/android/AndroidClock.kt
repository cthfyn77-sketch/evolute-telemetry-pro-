package com.evolute.core.android
import android.os.SystemClock
import java.time.Instant
data class AndroidClockReading(val wallClockUtc:Instant,val monotonicElapsedRealtimeMs:Long)
class AndroidClock {
 fun read():AndroidClockReading=AndroidClockReading(Instant.now(),SystemClock.elapsedRealtime())
}
