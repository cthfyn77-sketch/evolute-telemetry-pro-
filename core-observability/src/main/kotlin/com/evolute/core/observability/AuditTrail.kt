package com.evolute.core.observability
import com.evolute.core.contracts.*
interface AuditTrail { fun append(record:AuditRecord):CoreResult<AuditRecord>; fun recordsForOperation(operationId:String):List<AuditRecord> }
class InMemoryAuditTrail:AuditTrail {
 private val lock=Any(); private val records=mutableListOf<AuditRecord>()
 override fun append(record:AuditRecord):CoreResult<AuditRecord> = synchronized(lock) {
  if(record.auditId.isBlank() || record.operationId.isBlank() || record.actorId.isBlank()) return@synchronized CoreResult.Rejected(CoreError(CoreErrorCode.VALIDATION_ERROR,"AUDIT_RECORD_INVALID"))
  if(records.any{it.auditId==record.auditId}) return@synchronized CoreResult.Rejected(CoreError(CoreErrorCode.CONFLICT,"AUDIT_ID_DUPLICATE"))
  records+=record.copy(details=record.details.toMap()); CoreResult.Success(records.last())
 }
 override fun recordsForOperation(operationId:String):List<AuditRecord> = synchronized(lock){records.filter{it.operationId==operationId}.toList()}
}
