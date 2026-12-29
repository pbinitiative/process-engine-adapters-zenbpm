/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

import java.io.ByteArrayInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants.END_ELEMENT
import javax.xml.stream.XMLStreamConstants.START_ELEMENT
import javax.xml.stream.XMLStreamException

/**
 * A process of a BPMN file.
 *
 * @property empty without any element in it, as a modeler writes the pool of a partner nobody has modelled
 */
internal data class BpmnProcess(val id: String?, val empty: Boolean)

/**
 * The processes of a BPMN file in their order, as the engine finds them: children of the root element named `process`, whatever their
 * namespace. `null` for a file that cannot be read. The engine refuses that one with a reason of its own.
 */
internal fun bpmnProcesses(file: ByteArray): List<BpmnProcess>? = try {
  val processes = mutableListOf<BpmnProcess>()
  val reader = xml().createXMLStreamReader(ByteArrayInputStream(file))
  var depth = 0
  var inProcess = false
  while (reader.hasNext()) {
    when (reader.next()) {
      START_ELEMENT -> when (++depth) {
        2 -> {
          inProcess = reader.localName.substringAfter(':') == "process"
          if (inProcess) processes += BpmnProcess(reader.getAttributeValue(null, "id"), empty = true)
        }
        3 -> if (inProcess) processes[processes.lastIndex] = processes.last().copy(empty = false)
      }
      END_ELEMENT -> depth--
    }
  }
  processes
} catch (e: XMLStreamException) {
  null
}

// The JDK's own, whatever else is on the classpath. It reads nothing but the file. Without namespaces a prefix nobody declared is no
// error, as it is none for the engine.
private fun xml(): XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
  setProperty(XMLInputFactory.SUPPORT_DTD, false)
  setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
  setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false)
}
