package com.evolute.core.configuration
import com.evolute.core.contracts.*
import java.time.Instant

interface ConfigurationRepository {
 fun current(configurationId:String):ConfigurationSnapshot?
 fun replace(expectedVersion:Long,snapshot:ConfigurationSnapshot):CoreResult<ConfigurationSnapshot>
}
class InMemoryConfigurationRepository(private val clock:()->Instant=Instant::now):ConfigurationRepository {
 private val lock=Any()
 private val snapshots=mutableMapOf<String,ConfigurationSnapshot>()
 override fun current(configurationId:String):ConfigurationSnapshot?=synchronized(lock){snapshots[configurationId]}
 override fun replace(expectedVersion:Long,snapshot:ConfigurationSnapshot):CoreResult<ConfigurationSnapshot> = synchronized(lock) {
  val actual=snapshots[snapshot.configurationId]?.version ?: 0L
  if(actual!=expectedVersion || snapshot.version!=expectedVersion+1) return@synchronized CoreResult.Rejected(CoreError(CoreErrorCode.CONFLICT,"CONFIGURATION_VERSION_CONFLICT"))
  if(snapshot.configurationId.isBlank() || snapshot.schemaVersion.isBlank() || snapshot.digest.isBlank()) return@synchronized CoreResult.Rejected(CoreError(CoreErrorCode.VALIDATION_ERROR,"CONFIGURATION_INVALID"))
  val immutable=snapshot.copy(values=snapshot.values.toMap(),updatedAtUtc=clock())
  snapshots[snapshot.configurationId]=immutable
  CoreResult.Success(immutable)
 }
}
