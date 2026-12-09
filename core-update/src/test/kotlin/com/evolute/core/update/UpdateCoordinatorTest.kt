package com.evolute.core.update
import com.evolute.core.compatibility.CompatibilityChecker
import org.junit.Assert.*
import org.junit.Test
class UpdateCoordinatorTest {
 @Test fun rejectsUnsignedPackage(){ val c=UpdateCoordinator(CompatibilityChecker()); val r=c.inspect(UpdateCandidate("1.0","digest",false,emptyList()),emptyMap(),emptyMap()); assertEquals(UpdateState.REJECTED,r.state); assertEquals("UPDATE_SIGNATURE_INVALID",r.reasonCode) }
 @Test fun acceptsSignedCompatibleCandidateForReview(){ val c=UpdateCoordinator(CompatibilityChecker()); val r=c.inspect(UpdateCandidate("1.0","digest",true,emptyList()),emptyMap(),emptyMap()); assertEquals(UpdateState.READY_TO_APPLY,r.state) }
}
