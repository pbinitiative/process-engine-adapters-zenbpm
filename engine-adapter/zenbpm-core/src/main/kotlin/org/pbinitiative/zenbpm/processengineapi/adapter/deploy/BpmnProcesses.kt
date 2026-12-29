/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

import java.io.StringReader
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
 * namespace.
 *
 * It is stricter than the engine, which also takes a file with something in front of the XML declaration or behind the root element.
 *
 * @throws XMLStreamException for a file that is not well-formed
 * @throws java.nio.charset.CharacterCodingException for a file that is not UTF-8, the only encoding the engine reads
 */
internal fun bpmnProcesses(file: ByteArray): List<BpmnProcess> {
  val processes = mutableListOf<BpmnProcess>()
  // Decoded here, because the parser prints a line to the standard error stream when it meets a byte that is no UTF-8.
  val text = file.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
  val reader = xml().createXMLStreamReader(StringReader(text))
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
  return processes
}

// The JDK's own, whatever else is on the classpath. It reads nothing but the file. Without namespaces a prefix nobody declared is no
// error, as it is none for the engine.
private fun xml(): XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
  setProperty(XMLInputFactory.SUPPORT_DTD, false)
  setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
  setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false)
}
