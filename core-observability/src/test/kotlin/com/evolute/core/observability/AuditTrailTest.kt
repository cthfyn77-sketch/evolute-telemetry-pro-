package com.evolute.core.observability
import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
class AuditTrailTest {
 @Test fun auditRecordsAreAppendOnlyAndUnique(){ val t=InMemoryAuditTrail(); val r=AuditRecord("a1","op1","EXPORT","user",Instant.EPOCH,"SUCCESS"); assertTrue(t.append(r) is CoreResult.Success); assertTrue(t.append(r) is CoreResult.Rejected); assertEquals(1,t.recordsForOperation("op1").size) }
}
