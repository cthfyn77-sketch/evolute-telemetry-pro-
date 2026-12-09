package com.evolute.core.diagnostics
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
class DiagnosticFindingTest {
 @Test fun reportDoesNotExposeMutableInputList(){ val source=mutableListOf(DiagnosticFinding("f1","core-data",DiagnosticSeverity.WARNING,"LOW_SPACE",Instant.EPOCH,setOf("history"))); val report=DiagnosticReport(source,Instant.EPOCH); source.clear(); assertEquals(1,report.findings.size) }
}
