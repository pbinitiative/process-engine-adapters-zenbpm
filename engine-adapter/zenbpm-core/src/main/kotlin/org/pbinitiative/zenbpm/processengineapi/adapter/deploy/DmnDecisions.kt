/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

/**
 * A decision of a DMN file.
 *
 * @property requires the ids of the decisions whose results it needs
 */
internal data class DmnDecision(val id: String?, val requires: List<String> = emptyList())

/**
 * The decisions of a DMN file in their order, as the engine finds them: children of the root element named `decision`, whatever their
 * namespace. Throws what [forEachElement] throws.
 */
internal fun dmnDecisions(file: ByteArray): List<DmnDecision> {
  val decisions = mutableListOf<DmnDecision>()
  var inDecision = false
  var inRequirement = false
  forEachElement(file) { depth, element ->
    when (depth) {
      2 -> {
        inDecision = element.name == "decision"
        inRequirement = false
        if (inDecision) decisions += DmnDecision(element["id"]?.ifEmpty { null })
      }
      3 -> inRequirement = inDecision && element.name == "informationRequirement"
      4 -> if (inRequirement && element.name == "requiredDecision") {
        val required = element["href"]?.removePrefix("#")
        if (required != null) decisions[decisions.lastIndex] = decisions.last().let { it.copy(requires = it.requires + required) }
      }
    }
  }
  return decisions
}

/** The ids of the decisions that need their own result, each by itself or through others, and of those that stand between two such circles. */
internal fun List<DmnDecision>.requiringThemselves(): List<String> {
  var left = this
  while (true) {
    // Whoever needs none of the others, or is needed by none of them, is in no circle.
    val ids = left.mapNotNull { it.id }.toSet()
    val required = left.flatMap { it.requires }.toSet()
    val next = left.filter { decision -> decision.id in required && decision.requires.any { it in ids } }
    if (next.size == left.size) return left.mapNotNull { it.id }
    left = next
  }
}
