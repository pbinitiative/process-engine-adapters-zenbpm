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
 * What keeps a process instance from going on.
 *
 * @property resolvedAt absent while the incident is open
 * @property jobKey the job that failed, absent for an incident without one
 */
data class IncidentRef @JsonCreator constructor(
  @JsonProperty("key", required = true) val key: Long,
  @JsonProperty("elementInstanceKey", required = true) val elementInstanceKey: Long,
  @JsonProperty("elementId", required = true) val elementId: String,
  @JsonProperty("processInstanceKey", required = true) val processInstanceKey: Long,
  @JsonProperty("message", required = true) val message: String,
  @JsonProperty("createdAt", required = true) val createdAt: Instant,
  @JsonProperty("resolvedAt") val resolvedAt: Instant? = null,
  @JsonProperty("jobKey") val jobKey: Long? = null,
)
