package com.evolute.core.architecture
data class ArchitectureDependency(val from:String,val to:String,val required:Boolean=true)
data class ArchitectureReport(val acyclic:Boolean,val cycles:List<List<String>>,val missingNodes:Set<String>)
class DependencyGraphValidator {
 fun validate(nodes:Set<String>,dependencies:List<ArchitectureDependency>):ArchitectureReport {
  val missing=dependencies.flatMap{listOf(it.from,it.to)}.filterNot{it in nodes}.toSet()
  val graph=nodes.associateWith{mutableListOf<String>()}
  dependencies.filter{it.from in nodes && it.to in nodes}.forEach{graph.getValue(it.from).add(it.to)}
  val visiting=linkedSetOf<String>(); val visited=mutableSetOf<String>(); val cycles=mutableListOf<List<String>>()
  fun visit(node:String) {
   if(node in visiting) { cycles += (visiting.dropWhile{it!=node}+node); return }
   if(!visited.add(node)) return
   visiting.add(node); graph[node].orEmpty().forEach(::visit); visiting.remove(node)
  }
  nodes.forEach(::visit)
  return ArchitectureReport(cycles.isEmpty() && missing.isEmpty(),cycles,missing)
 }
}
