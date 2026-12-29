/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import java.time.Instant

/** Which jobs to list. What is `null` does not filter. */
data class JobFilter(
  val type: String? = null,
  val processInstanceKey: Long? = null,
  val assignee: String? = null,
  val state: JobState? = null,
) {
  init {
    require(state != JobState.UNKNOWN) { "The engine cannot be asked for jobs in a state the adapter does not know." }
  }
}

/**
 * Which process instances to list. What is `null` does not filter.
 *
 * @property includeChildProcesses whether sub-processes and multi-instance bodies are listed as well. A called process always is.
 * @property createdFrom lists the instances created at this moment or later, to the millisecond
 * @property elementId lists the instances with a token that waits at this element, or ended there
 */
data class InstanceFilter(
  val bpmnProcessId: String? = null,
  val processDefinitionKey: Long? = null,
  val businessKey: String? = null,
  val parentProcessInstanceKey: Long? = null,
  val state: ProcessInstanceState? = null,
  val includeChildProcesses: Boolean? = null,
  val createdFrom: Instant? = null,
  val elementId: String? = null,
) {
  init {
    require(state != ProcessInstanceState.UNKNOWN) { "The engine cannot be asked for instances in a state the adapter does not know." }
  }
}
