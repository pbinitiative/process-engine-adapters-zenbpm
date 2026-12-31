/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue

/**
 * What an evaluation gave.
 *
 * @property decision the decision that was asked for. Those it requires are left out.
 * @property output its result
 */
data class DecisionResult(val decisionInstanceKey: Long, val decision: EvaluatedDecision, val output: DecisionOutput)

/**
 * A decision that was evaluated. The answer also has a version, which is left out: it is that of the file, and not that of the decision.
 *
 * @property resourceId the id of its DMN file, as its `definitions` have it
 * @property resourceKey the definition of the DMN file
 * @property outputNames the names of the outputs of its table, an empty text for one without a name. `null` when no rule matched, and when the decision is no table.
 */
data class EvaluatedDecision(
  val id: String,
  val name: String,
  val type: DecisionType,
  val resourceId: String,
  val resourceKey: Long,
  val outputNames: List<String>? = null,
)

enum class DecisionType {
  DECISION_TABLE,
  LITERAL_EXPRESSION,
  CONTEXT,

  /** A type this version of the adapter does not know. */
  @JsonEnumDefaultValue
  UNKNOWN,
}
