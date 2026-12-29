/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonEnumDefaultValue
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue
import java.time.Instant

/**
 * One row of the engine's process instances. A sub-process, a multi-instance body and a called process are rows of their own, see
 * [processType] and [parentProcessInstanceKey].
 *
 * @property bpmnProcessId absent in the answer to a start at an element
 * @property activeElementInstances where the tokens of this row stand. `null` in a list and in the answer to a start at an element,
 *   where the engine does not say, and nowhere else.
 * @property incidentCount unresolved incidents, in a list only
 */
data class ProcessInstanceRef @JsonCreator constructor(
  @JsonProperty("key", required = true) val key: Long,
  @JsonProperty("processDefinitionKey", required = true) val processDefinitionKey: Long,
  @JsonProperty("bpmnProcessId") val bpmnProcessId: String? = null,
  @JsonProperty("version", required = true) val version: Int,
  @JsonProperty("versionTag") val versionTag: String? = null,
  @JsonProperty("businessKey") val businessKey: String? = null,
  @JsonProperty("createdAt", required = true) val createdAt: Instant,
  @JsonProperty("state", required = true) val state: ProcessInstanceState,
  @JsonProperty("processType", required = true) val processType: ProcessType,
  @JsonProperty("parentProcessInstanceKey") val parentProcessInstanceKey: Long? = null,
  @JsonProperty("variables", required = true) val variables: Map<String, Any?>,
  @JsonProperty("activeElementInstances") val activeElementInstances: List<ElementInstanceRef>? = null,
  @JsonProperty("incidentCount") val incidentCount: Int? = null,
)

/** A token of a process instance. */
data class ElementInstanceRef @JsonCreator constructor(
  @JsonProperty("elementInstanceKey", required = true) val elementInstanceKey: Long,
  @JsonProperty("elementId", required = true) val elementId: String,
  @JsonProperty("state", required = true) val state: String,
  @JsonProperty("createdAt", required = true) val createdAt: Instant,
)

enum class ProcessInstanceState(@get:JsonValue val wireName: String) {
  ACTIVE("active"),
  COMPLETED("completed"),
  TERMINATED("terminated"),
  FAILED("failed"),

  /** A state this version of the adapter does not know. Nothing can be concluded from it, also not that the instance has ended. */
  @JsonEnumDefaultValue
  UNKNOWN("unknown"),
}

/** What started a row: [DEFAULT] is an instance somebody started. */
enum class ProcessType(@get:JsonValue val wireName: String) {
  DEFAULT("default"),
  MULTI_INSTANCE("multiInstance"),
  SUBPROCESS("subprocess"),
  CALL_ACTIVITY("callActivity"),

  /** A type this version of the adapter does not know. */
  @JsonEnumDefaultValue
  UNKNOWN("unknown"),
}
