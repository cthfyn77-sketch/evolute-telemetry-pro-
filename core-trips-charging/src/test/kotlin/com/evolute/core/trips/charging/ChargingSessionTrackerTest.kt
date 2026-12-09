package com.evolute.core.trips.charging
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
class ChargingSessionTrackerTest {
 @Test fun energyPauseDoesNotFinishSession(){ val t=ChargingSessionTracker(); val at=Instant.EPOCH; val s=t.cableConnected(at); t.energyStarted(at.plusSeconds(60)); t.energyStopped(at.plusSeconds(120)); assertEquals(s.sessionId,t.current()!!.sessionId); assertEquals("COMPLETED",t.cableDisconnected(at.plusSeconds(180))!!.status); assertNull(t.current()) }
}
