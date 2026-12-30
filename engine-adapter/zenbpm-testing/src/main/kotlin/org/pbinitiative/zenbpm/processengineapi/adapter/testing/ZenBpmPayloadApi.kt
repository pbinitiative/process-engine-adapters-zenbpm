/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.testing.api.ProcessTestPayloadApi

/** Reads and changes the variables of instances and tasks. */
internal class ZenBpmPayloadApi : ProcessTestPayloadApi {
  override fun updateProcessPayload(instanceId: String, payload: Map<String, Any?>) = notYet()
  override fun getProcessPayload(instanceId: String): Map<String, Any?> = notYet()
  override fun getTaskPayload(taskId: String): Map<String, Any?> = notYet()

  private fun notYet(): Nothing = throw UnsupportedOperationException("Not built yet.")
}
