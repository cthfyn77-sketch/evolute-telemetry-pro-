package com.evolute.telemetrypro.data

import kotlinx.coroutines.sync.Mutex

/**
 * Serializes EVA Assist requests that can rotate the shared access/refresh token pair.
 * MainActivity and CollectorService run in the same app process and share this mutex.
 */
object EvaAssistApiMutex {
    val mutex = Mutex()
}
