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

/** An element of a model file as the engine sees it, which goes by the local name and looks at no namespace. */
internal class ModelElement(val name: String, private val attributes: (String) -> String?) {

  operator fun get(attribute: String): String? = attributes(attribute)
}

/**
 * Tells [visit] of every element of a BPMN or DMN file at its start, with its depth. The root element has the depth 1.
 *
 * It is stricter than the engine, which also takes a file with something in front of the XML declaration or behind the root element.
 *
 * @throws XMLStreamException for a file that is not well-formed
 * @throws java.nio.charset.CharacterCodingException for a file that is not UTF-8, the only encoding the engine reads
 */
internal fun forEachElement(file: ByteArray, visit: (depth: Int, element: ModelElement) -> Unit) {
  // Decoded here, because the parser prints a line to the standard error stream when it meets a byte that is no UTF-8.
  val text = file.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
  val reader = xml().createXMLStreamReader(StringReader(text))
  var depth = 0
  while (reader.hasNext()) {
    when (reader.next()) {
      START_ELEMENT -> visit(++depth, ModelElement(reader.localName.substringAfter(':')) { reader.getAttributeValue(null, it) })
      END_ELEMENT -> depth--
    }
  }
}

// The JDK's own, whatever else is on the classpath. It reads nothing but the file. Without namespaces a prefix nobody declared is no
// error, as it is none for the engine.
private fun xml(): XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
  setProperty(XMLInputFactory.SUPPORT_DTD, false)
  setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
  setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false)
}
