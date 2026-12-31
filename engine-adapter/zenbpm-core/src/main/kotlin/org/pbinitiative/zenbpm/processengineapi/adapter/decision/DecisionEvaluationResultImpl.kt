/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.decision

import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationOutput
import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionOutput
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.EvaluatedDecision

/** The result of a decision, whichever shape it has, see decision 29 in the repository's DECISIONS.md. */
internal class DecisionEvaluationResultImpl(private val result: DecisionResult) : DecisionEvaluationResult {

  private val singleOutputHasName = result.decision.singleOutputHasName()

  override fun asSingle(): DecisionEvaluationOutput = output(result.output)

  override fun asList(): List<DecisionEvaluationOutput> = when {
    result.output.isNull -> emptyList()
    else -> checkNotNull(result.output.entries()) { "The result of the decision '${result.decision.id}' is ${result.output}, and no list. Use asSingle()." }.map(::output)
  }

  /** The engine has no more of what other adapters say here. A key without a value is left out. */
  override fun meta(): Map<String, String> = with(result) {
    mapOf(
      "decisionDefinitionId" to decision.id,
      "decisionDefinitionName" to decision.name,
      "decisionRequirementsId" to decision.resourceId,
      "decisionRequirementsKey" to "${decision.resourceKey}",
      "decisionInstanceKey" to "$decisionInstanceKey",
    ).filterValues { it.isNotEmpty() }
  }

  private fun output(output: DecisionOutput) = DecisionEvaluationOutputImpl(result.decision.id, output, singleOutputHasName)

  /**
   * Whether the decision is a table with one output that has a name, so that an object with one value is that output, and not the value of the decision. When no rule
   * matched, the engine names no outputs. An object is then the empty result of an aggregation, which there is only for one output with a name.
   */
  private fun EvaluatedDecision.singleOutputHasName(): Boolean {
    val names = outputNames
    return type == DecisionType.DECISION_TABLE && (names == null || names.singleOrNull().orEmpty().isNotEmpty())
  }
}

/**
 * The result of a decision, or one entry of its list.
 *
 * @param singleOutputHasName whether an object with one value is the single output of a table with its name
 */
internal class DecisionEvaluationOutputImpl(
  private val decisionId: String,
  private val output: DecisionOutput,
  private val singleOutputHasName: Boolean,
) : DecisionEvaluationOutput {

  override fun <T : Any> asType(type: Class<T>): T? {
    val named = if (singleOutputHasName) output.onlyValue() else null
    val value = named ?: output
    return converted({ "$value, and cannot be converted to ${type.name}" + if (named == null) "" else ". It is the only output of a table; asMap() has it with its name" }) { value.convertTo(type) }
  }

  override fun asMap(): Map<String, Any?>? = when {
    output.isNull -> null
    else -> checkNotNull(converted({ "$output that cannot be read" }) { output.asMap() }) { "The result of the decision '$decisionId' is $output, and has no names for a map. Use asType()." }
  }

  // Whose text and cause quote nothing of the value, which is the application's data.
  private fun <T> converted(what: () -> String, convert: () -> T): T = try {
    convert()
  } catch (e: IllegalArgumentException) {
    throw IllegalStateException("The result of the decision '$decisionId' is ${what()}. ${e.message}", e)
  }
}
