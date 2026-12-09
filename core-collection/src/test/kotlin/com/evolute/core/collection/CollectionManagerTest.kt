package com.evolute.core.collection
import com.evolute.core.contracts.*
import com.evolute.core.data.InMemoryObservationRepository
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
class CollectionManagerTest {
 @Test fun persistsRawBeforeQualityAssessment(){
  val raw=RawObservation("o1","vehicle","1",null,Instant.EPOCH,Instant.EPOCH,mapOf("soc" to "40"),"digest")
  val repo=InMemoryObservationRepository()
  val manager=CollectionManager(TelemetrySource{raw},repo,ObservationQualityEvaluator{DataQualityAssessment(it.observationId,DataQualityStatus.VALID,Instant.EPOCH)})
  assertTrue(manager.collectOnce() is CoreResult.Success); assertNotNull(repo.find("o1"))
 }
}
