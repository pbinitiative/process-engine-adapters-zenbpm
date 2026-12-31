/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import java.io.StringReader
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants.END_ELEMENT
import javax.xml.stream.XMLStreamConstants.START_ELEMENT

/**
 * A sub-process as the model has it.
 *
 * @property outputs the names of the variables it hands to the instance around
 */
internal class SubProcessOfModel(val id: String, val isEvent: Boolean, val outputs: Set<String>)

/** The sub-processes of a model the engine has, each under the ids of the elements right in it. */
internal class SubProcessesOfModel(bpmn: String) {

  private val byElement = mutableMapOf<String, SubProcessOfModel>()

  init {
    // What is open at the moment, from the root on.
    val open = ArrayDeque<Open>()
    val reader = xml().createXMLStreamReader(StringReader(bpmn.removePrefix("\uFEFF")))
    while (reader.hasNext()) {
      when (reader.next()) {
        START_ELEMENT -> {
          val element = Open(reader.localName.substringAfter(':'), reader.getAttributeValue(null, "id"), reader.getAttributeValue(null, "triggeredByEvent") == "true")
          element.id?.let { open.lastOrNull()?.elements?.add(it) }
          // An output belongs to what is around its ioMapping and the extensionElements.
          if (element.name == "output" && open.lastOrNull()?.name == "ioMapping") reader.getAttributeValue(null, "target")?.let { open.getOrNull(open.size - 3)?.outputs?.add(it) }
          open += element
        }
        END_ELEMENT -> open.removeLast().run { if (name == "subProcess" && id != null) SubProcessOfModel(id, isEvent, outputs).let { elements.associateWithTo(byElement) { _ -> it } } }
      }
    }
  }

  /** The sub-process an element is right in, or `null` for one of the process itself. */
  fun around(elementId: String): SubProcessOfModel? = byElement[elementId]

  private class Open(val name: String, val id: String?, val isEvent: Boolean) {
    val elements = mutableListOf<String>()
    val outputs = mutableSetOf<String>()
  }

  // As the engine reads a model: by local names, and a prefix nobody declared is no error.
  private fun xml(): XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
    setProperty(XMLInputFactory.SUPPORT_DTD, false)
    setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false)
  }
}
