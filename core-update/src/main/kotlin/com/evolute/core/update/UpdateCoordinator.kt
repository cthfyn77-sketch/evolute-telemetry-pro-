package com.evolute.core.update
import com.evolute.core.compatibility.CompatibilityChecker
import com.evolute.core.contracts.*
import java.time.Instant
enum class UpdateState { IDLE, RECEIVED, SIGNATURE_VERIFIED, COMPATIBILITY_CHECKED, READY_TO_APPLY, APPLYING, APPLIED, REJECTED, UNKNOWN, RECONCILING }
data class UpdateCandidate(val version:String,val packageDigest:String,val signatureValid:Boolean,val requirements:List<CompatibilityRequirement>)
data class UpdateSnapshot(val state:UpdateState,val candidateVersion:String?,val reasonCode:String?,val changedAtUtc:Instant)
class UpdateCoordinator(private val compatibility:CompatibilityChecker,private val clock:()->Instant=Instant::now) {
 private var current=UpdateSnapshot(UpdateState.IDLE,null,null,clock())
 @Synchronized fun snapshot()=current
 @Synchronized fun inspect(candidate:UpdateCandidate,componentVersions:Map<String,String>,contractVersions:Map<String,String>):UpdateSnapshot {
  if(candidate.version.isBlank() || candidate.packageDigest.isBlank()) return set(UpdateState.REJECTED,candidate.version,"UPDATE_METADATA_INVALID")
  if(!candidate.signatureValid) return set(UpdateState.REJECTED,candidate.version,"UPDATE_SIGNATURE_INVALID")
  set(UpdateState.SIGNATURE_VERIFIED,candidate.version,null)
  val report=compatibility.check(candidate.requirements,componentVersions,contractVersions)
  if(!report.compatible) return set(UpdateState.REJECTED,candidate.version,"UPDATE_INCOMPATIBLE")
  set(UpdateState.COMPATIBILITY_CHECKED,candidate.version,null)
  return set(UpdateState.READY_TO_APPLY,candidate.version,null)
 }
 private fun set(state:UpdateState,version:String?,reason:String?)=UpdateSnapshot(state,version,reason,clock()).also{current=it}
}
