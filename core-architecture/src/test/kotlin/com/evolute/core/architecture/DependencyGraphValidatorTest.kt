package com.evolute.core.architecture
import org.junit.Assert.*
import org.junit.Test
class DependencyGraphValidatorTest {
 @Test fun detectsCycle(){ val r=DependencyGraphValidator().validate(setOf("a","b","c"),listOf(ArchitectureDependency("a","b"),ArchitectureDependency("b","c"),ArchitectureDependency("c","a"))); assertFalse(r.acyclic); assertTrue(r.cycles.isNotEmpty()) }
 @Test fun detectsMissingDependencyNode(){ val r=DependencyGraphValidator().validate(setOf("a"),listOf(ArchitectureDependency("a","missing"))); assertFalse(r.acyclic); assertTrue(r.missingNodes.contains("missing")) }
}
