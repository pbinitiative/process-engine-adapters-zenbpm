/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import java.time.Instant

/**
 * An element a process instance entered, a sequence flow included.
 *
 * @property completedAt absent while the element is active
 */
data class HistoryEntry @JsonCreator constructor(
  @JsonProperty("key", required = true) val key: Long,
  @JsonProperty("elementId", required = true) val elementId: String,
  @JsonProperty("elementType", required = true) val elementType: String,
  @JsonProperty("processInstanceKey", required = true) val processInstanceKey: Long,
  @JsonProperty("createdAt", required = true) val createdAt: Instant,
  @JsonProperty("completedAt") val completedAt: Instant? = null,
  @JsonProperty("inputVariables", required = true) val inputVariables: Map<String, Any?>,
  @JsonProperty("outputVariables") val outputVariables: Map<String, Any?>? = null,
)
