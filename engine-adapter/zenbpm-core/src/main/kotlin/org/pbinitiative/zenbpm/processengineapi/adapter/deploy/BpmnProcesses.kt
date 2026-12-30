/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

/**
 * A process of a BPMN file.
 *
 * @property empty without any element in it, as a modeler writes the pool of a partner nobody has modelled
 */
internal data class BpmnProcess(val id: String?, val empty: Boolean)

/**
 * The processes of a BPMN file in their order, as the engine finds them: children of the root element named `process`, whatever their
 * namespace. Throws what [forEachElement] throws.
 */
internal fun bpmnProcesses(file: ByteArray): List<BpmnProcess> {
  val processes = mutableListOf<BpmnProcess>()
  var inProcess = false
  forEachElement(file) { depth, element ->
    when (depth) {
      2 -> {
        inProcess = element.name == "process"
        if (inProcess) processes += BpmnProcess(element["id"], empty = true)
      }
      3 -> if (inProcess) processes[processes.lastIndex] = processes.last().copy(empty = false)
    }
  }
  return processes
}
