package com.evolute.core.compatibility
import com.evolute.core.contracts.*
import java.time.Instant

class CompatibilityChecker(private val clock:()->Instant=Instant::now) {
 fun check(requirements:List<CompatibilityRequirement>,actualVersions:Map<String,String>,actualContractVersions:Map<String,String> = emptyMap()):CompatibilityReport {
  val violations=mutableListOf<String>()
  requirements.forEach { requirement ->
   val actual=actualVersions[requirement.componentId]
   if(actual==null) violations += "MISSING_COMPONENT:${requirement.componentId}"
   else if(compareVersions(actual,requirement.minimumVersion)<0) violations += "VERSION_TOO_OLD:${requirement.componentId}"
   val maximum=requirement.maximumExclusiveVersion
   if(actual!=null && maximum!=null && compareVersions(actual,maximum)>=0) violations += "VERSION_TOO_NEW:${requirement.componentId}"
   requirement.requiredContractVersions.forEach { (id,required) ->
    val contract=actualContractVersions[id]
    if(contract==null || compareVersions(contract,required)<0) violations += "CONTRACT_INCOMPATIBLE:$id"
   }
  }
  return CompatibilityReport(violations.isEmpty(),clock(),violations,actualVersions.toMap())
 }
 private fun compareVersions(left:String,right:String):Int {
  val a=left.split(".").map { it.toIntOrNull() ?: return Int.MIN_VALUE }
  val b=right.split(".").map { it.toIntOrNull() ?: return Int.MIN_VALUE }
  for(i in 0 until maxOf(a.size,b.size)) {
   val x=a.getOrElse(i){0}; val y=b.getOrElse(i){0}
   if(x!=y) return x.compareTo(y)
  }
  return 0
 }
}
