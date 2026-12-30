/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef

/** Says where an instance stands, for the person who reads why a test failed. */
internal class Standing(private val reader: InstanceReader) {

  /** One sentence for the instance, one for each process it called, and one for the incidents. It asks the engine, and says so when that does not answer. */
  fun of(processInstanceKey: Long): String = try {
    reader.instance(processInstanceKey)?.let(::describe) ?: "The engine has no process instance $processInstanceKey."
  } catch (e: ZenBpmException) {
    "Where the process instance $processInstanceKey stands could not be read: ${e.message}"
  }

  private fun describe(instance: ProcessInstanceRef): String {
    if (instance.state.hasEnded) return "${instance.name} is ${instance.state.wireName}."
    val rows = reader.activeRowsOfAll(instance)
    // A piece of an instance stands behind the row around it, so the last one that is none is the instance it belongs to.
    val instances = mutableListOf<Pair<ProcessInstanceRef, MutableList<ProcessInstanceRef>>>()
    val owners = mutableMapOf<Long, MutableList<ProcessInstanceRef>>()
    rows.forEach { row ->
      val pieces = owners[row.parentProcessInstanceKey]?.takeIf { row.isPartOfParent } ?: mutableListOf<ProcessInstanceRef>().also { instances += row to it }
      pieces += row
      owners[row.key] = pieces
    }
    return instances.joinToString(" ") { (first, pieces) -> "${first.name} is ${first.state.wireName}${elements(pieces)}." } + incidents(rows)
  }

  private fun elements(rows: List<ProcessInstanceRef>): String {
    val active = rows.mapNotNull { reader.instance(it.key) }.flatMap { it.activeElementInstances.orEmpty() }.filter { it.state == WAITING || it.state == FAILED }
    // Each iteration of a multi-instance element has its name.
    val places = active.map { "'${it.elementId}'" + if (it.state == FAILED) " (failed)" else "" }.distinct()
    return if (places.isEmpty()) "" else places.joinToString(prefix = " and stands at ")
  }

  private fun incidents(rows: List<ProcessInstanceRef>): String = reader.incidentsOf(rows).filter { it.resolvedAt == null }.joinToString("") { " Incident at '${it.elementId}': ${it.message.removeSuffix(".")}." }

  private val ProcessInstanceRef.name get() = "The process instance $key${bpmnProcessId?.let { " of '$it'" }.orEmpty()}"

  companion object {
    /** The states of an active element that say something. The engine's interface files do not name its states. */
    const val WAITING = "TokenStateWaiting"
    const val FAILED = "TokenStateFailed"
    const val RUNNING = "TokenStateRunning"
  }
}
