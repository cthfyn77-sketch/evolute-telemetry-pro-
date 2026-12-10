package com.evolute.telemetrypro.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiClientAuthPolicyTest {
    @Test
    fun onlyUnauthorizedRefreshResponseInvalidatesStoredSession() {
        assertTrue(ApiClient.isTerminalRefreshStatus(401))
        assertFalse(ApiClient.isTerminalRefreshStatus(400))
        assertFalse(ApiClient.isTerminalRefreshStatus(403))
        assertFalse(ApiClient.isTerminalRefreshStatus(429))
        assertFalse(ApiClient.isTerminalRefreshStatus(500))
        assertFalse(ApiClient.isTerminalRefreshStatus(503))
    }
}
