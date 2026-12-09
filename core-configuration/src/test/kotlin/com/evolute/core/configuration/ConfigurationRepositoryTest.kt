package com.evolute.core.configuration
import com.evolute.core.contracts.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
class ConfigurationRepositoryTest {
 @Test fun compareAndSetRejectsStaleVersion() {
  val now=Instant.parse("2026-12-09T00:00:00Z")
  val repo=InMemoryConfigurationRepository{now}
  val snap=ConfigurationSnapshot("main","1",1,mapOf("polling" to "adaptive"),"digest",now,now)
  assertTrue(repo.replace(0,snap) is CoreResult.Success)
  assertTrue(repo.replace(0,snap) is CoreResult.Rejected)
 }
}
