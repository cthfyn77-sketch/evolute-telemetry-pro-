package com.evolute.core.diagnostics
import java.time.Instant
enum class DiagnosticSeverity { INFO, WARNING, ERROR, CRITICAL }
data class DiagnosticFinding(val findingId:String,val componentId:String,val severity:DiagnosticSeverity,val reasonCode:String,val detectedAtUtc:Instant,val affectedCapabilities:Set<String>,val evidenceRefs:Set<String> = emptySet(),val correctiveActionRequired:Boolean=false)
