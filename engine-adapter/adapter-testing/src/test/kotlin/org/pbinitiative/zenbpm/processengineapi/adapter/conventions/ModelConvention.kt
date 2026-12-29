/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory

/**
 * What every `.bpmn` file has to keep. It carries its diagram, because people read it in a modeler: a shape for every flow
 * node, participant and boundary event, an edge for every sequence flow, and nothing the model does not hold. And its flow nodes
 * name their sequence flows, because the engine follows `incoming` and `outgoing` and not the `sourceRef` of a flow: it deploys
 * a model without them, and fails its instances.
 */
internal object ModelConvention {

  private const val BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL"
  private const val BPMN_DI = "http://www.omg.org/spec/BPMN/20100524/DI"
  private const val DC = "http://www.omg.org/spec/DD/20100524/DC"
  private const val DI = "http://www.omg.org/spec/DD/20100524/DI"

  private val containers = setOf("process", "subProcess", "transaction", "adHocSubProcess")

  // the elements a container holds that are drawn as a node, by the end of their name
  private val nodes = listOf("Event", "Task", "Gateway", "task", "subProcess", "transaction", "adHocSubProcess", "callActivity")

  fun violations(repository: RepositoryFiles): List<String> {
    val models = repository.withExtension("bpmn")
    check(models.isNotEmpty()) { "There is no model below ${repository.root}: this check looks in the wrong place." }
    return models.flatMap { file -> violations(parse(file)).map { "${repository.nameOf(file)}: $it" } }
  }

  private fun violations(model: Document): List<String> = buildList {
    val elements = model.elements(BPMN, "*")
    val nodes = elements.filter { it.isNode() }
    val flows = elements.filter { it.localName == "sequenceFlow" }
    val shapes = model.drawn("BPMNShape", DC, "Bounds", 1)
    val edges = model.drawn("BPMNEdge", DI, "waypoint", 2)

    (nodes + elements.filter { it.localName == "participant" }).filter { it.id !in shapes }.forEach { add("'${it.id}' has no shape") }
    flows.filter { it.id !in edges }.forEach { add("the flow '${it.id}' has no edge") }
    val ids = elements.map { it.id }.toSet()
    (shapes + edges).filter { it !in ids }.forEach { add("the diagram draws '$it', which the model does not hold") }

    fun missing(end: String, reference: String) = flows
      .filter { flow -> nodes.filter { it.id == flow.getAttribute(end) }.none { it.names(reference, flow.id) } }
      .forEach { add("'${it.getAttribute(end)}' does not name the flow '${it.id}' as $reference") }
    missing("sourceRef", "outgoing")
    missing("targetRef", "incoming")
  }

  private val Element.id: String get() = getAttribute("id")

  private fun Element.isNode() = (parentNode as? Element)?.localName in containers && nodes.any { localName.endsWith(it) }

  private fun Element.names(reference: String, flow: String) = children().any { it.localName == reference && it.textContent.trim() == flow }

  private fun Element.children(): List<Element> = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

  private fun Document.elements(namespace: String, name: String): List<Element> =
    getElementsByTagNameNS(namespace, name).let { found -> (0 until found.length).map { found.item(it) as Element } }

  // what the diagram draws with enough of the given child: bounds for a shape, waypoints for an edge
  private fun Document.drawn(kind: String, namespace: String, child: String, atLeast: Int): Set<String> = elements(BPMN_DI, kind)
    .filter { it.getElementsByTagNameNS(namespace, child).length >= atLeast }
    .map { it.getAttribute("bpmnElement") }
    .toSet()

  private fun parse(file: Path): Document = DocumentBuilderFactory.newInstance()
    .apply {
      isNamespaceAware = true
      setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }
    .newDocumentBuilder()
    .parse(file.toFile())
}
