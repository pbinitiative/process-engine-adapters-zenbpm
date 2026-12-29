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
 * One version of a process.
 *
 * @property archivedAt since when no instance starts from it any more
 * @property bpmnData the model, absent in a list
 */
data class ProcessDefinitionRef @JsonCreator constructor(
  @JsonProperty("key", required = true) val key: Long,
  @JsonProperty("bpmnProcessId", required = true) val bpmnProcessId: String,
  @JsonProperty("version", required = true) val version: Int,
  @JsonProperty("versionTag") val versionTag: String? = null,
  @JsonProperty("archivedAt") val archivedAt: Instant? = null,
  @JsonProperty("bpmnData") val bpmnData: String? = null,
)
