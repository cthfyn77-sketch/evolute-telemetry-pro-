package com.evolute.core.compatibility
import com.evolute.core.contracts.CompatibilityRequirement
import org.junit.Assert.*
import org.junit.Test
class CompatibilityCheckerTest {
 @Test fun reportsOldComponentAndMissingContract() {
  val report=CompatibilityChecker().check(listOf(CompatibilityRequirement("core-data","1.2.0",requiredContractVersions=mapOf("C-011" to "1.0.0"))),mapOf("core-data" to "1.1.9"),emptyMap())
  assertFalse(report.compatible)
  assertTrue(report.violations.contains("VERSION_TOO_OLD:core-data"))
  assertTrue(report.violations.contains("CONTRACT_INCOMPATIBLE:C-011"))
 }
}
