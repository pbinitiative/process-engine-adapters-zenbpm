/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonEnumDefaultValue
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.JsonValue
import com.fasterxml.jackson.annotation.Nulls
import java.time.Instant

/**
 * A job as the REST API describes it. One that came over the job stream carries less.
 *
 * @property assignee absent or empty while nobody is assigned: the engine uses both
 * @property listenerEventType `start` or `end` for the job of an execution listener, absent for the job of an element
 * @property deliveryToken token of the latest delivery over the job stream, `0` before the first one. A failure and an extension name
 *   the token of their own delivery, and not this one.
 */
data class JobRef @JsonCreator constructor(
  @JsonProperty("key", required = true) val key: Long,
  @JsonProperty("type", required = true) val type: String,
  @JsonProperty("state", required = true) val state: JobState,
  @JsonProperty("elementId", required = true) val elementId: String,
  @JsonProperty("elementType", required = true) val elementType: String,
  @JsonProperty("elementInstanceKey", required = true) val elementInstanceKey: Long,
  @JsonProperty("processInstanceKey", required = true) val processInstanceKey: Long,
  @JsonProperty("createdAt", required = true) val createdAt: Instant,
  @JsonProperty("inputVariables", required = true) val inputVariables: Map<String, Any?>,
  @JsonProperty("outputVariables") val outputVariables: Map<String, Any?>? = null,
  @JsonProperty("taskHeaders") @JsonSetter(nulls = Nulls.AS_EMPTY) val taskHeaders: Map<String, String> = emptyMap(),
  @JsonProperty("assignee") val assignee: String? = null,
  @JsonProperty("listenerEventType") val listenerEventType: String? = null,
  @JsonProperty("retries") val retries: Int? = null,
  @JsonProperty("attempts") val attempts: Int? = null,
  @JsonProperty("retryAt") val retryAt: Instant? = null,
  @JsonProperty("lastFailureMessage") val lastFailureMessage: String? = null,
  @JsonProperty("deliveryToken") val deliveryToken: Long? = null,
)

enum class JobState(@get:JsonValue val wireName: String) {
  ACTIVE("active"),
  COMPLETED("completed"),
  TERMINATED("terminated"),
  FAILED("failed"),

  /** A state this version of the adapter does not know. Nothing can be concluded from it, also not that the job has ended. */
  @JsonEnumDefaultValue
  UNKNOWN("unknown"),
}
