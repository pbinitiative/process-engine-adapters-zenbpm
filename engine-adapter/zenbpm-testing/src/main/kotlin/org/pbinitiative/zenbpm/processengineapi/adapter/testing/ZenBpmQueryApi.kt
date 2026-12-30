/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestQueryApi
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.util.function.Predicate

/** Looks at the instances of a test without waiting. */
internal class ZenBpmQueryApi(private val calls: EngineCalls) : ProcessTestQueryApi {

  override fun getSupportedRestrictions(): Set<String> = emptySet()

  override fun findUserTasks(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?): List<TaskInformation> =
    throw UnsupportedOperationException("Not built yet.")

  override fun findExternalTasks(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?): List<TaskInformation> =
    throw UnsupportedOperationException("Not built yet.")

  /** Also for an instance the test did not start. */
  override fun getProcessInformation(instanceId: String): ProcessInformation? = instanceId.toLongOrNull()?.let { key -> calls.call { instance(key) } }?.let {
    ProcessInformation(
      instanceId = "${it.key}",
      meta = listOfNotNull(
        CommonRestrictions.PROCESS_INSTANCE_ID to "${it.key}",
        CommonRestrictions.PROCESS_DEFINITION_ID to "${it.processDefinitionKey}",
        it.bpmnProcessId?.let { id -> CommonRestrictions.PROCESS_DEFINITION_KEY to id },
        it.businessKey?.let { key -> CommonRestrictions.BUSINESS_KEY to key },
      ).toMap(),
    )
  }
}
