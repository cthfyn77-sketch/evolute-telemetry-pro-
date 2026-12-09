package com.evolute.core.data
import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
class ObservationRepositoryTest {
 private fun observation(digest:String="d1")=RawObservation("o1","vehicle","1",null,Instant.EPOCH,Instant.EPOCH,mapOf("soc" to "42"),digest)
 @Test fun identicalDuplicateIsIdempotent(){ val repo=InMemoryObservationRepository(); assertTrue(repo.append(observation()) is CoreResult.Success); assertTrue(repo.append(observation()) is CoreResult.Success) }
 @Test fun sameIdDifferentDigestIsIntegrityError(){ val repo=InMemoryObservationRepository(); repo.append(observation()); val r=repo.append(observation("d2")); assertTrue(r is CoreResult.Rejected); assertEquals(CoreErrorCode.INTEGRITY_ERROR,(r as CoreResult.Rejected).error.code) }
}
