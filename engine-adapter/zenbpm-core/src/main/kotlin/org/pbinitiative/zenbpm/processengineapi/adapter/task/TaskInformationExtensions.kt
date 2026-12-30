/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef

/**
 * What the application learns of a service task besides its payload. A restriction of a subscription is compared with the entry of the same name.
 *
 * @param elementInstanceKey `null` when nobody asked for it
 */
internal fun WaitingJobRef.toTaskInformation(instance: OwningInstance, elementInstanceKey: Long?): TaskInformation = TaskInformation(
  taskId = "$key",
  meta = headerMeta(headers) + metaOf(
    CommonRestrictions.PROCESS_INSTANCE_ID to "${instance.key}",
    CommonRestrictions.PROCESS_DEFINITION_KEY to instance.bpmnProcessId,
    CommonRestrictions.PROCESS_DEFINITION_ID to "${instance.processDefinitionKey}",
    CommonRestrictions.BUSINESS_KEY to instance.businessKey,
    CommonRestrictions.ACTIVITY_ID to elementId,
    CommonRestrictions.ACTIVITY_INSTANCE_ID to elementInstanceKey?.toString(),
    CommonRestrictions.EXECUTION_ID to elementInstanceKey?.toString(),
    "topicName" to type,
    "creationDate" to "$createdAt",
    TaskInformation.RETRIES to "$retries",
  ),
)

/** The headers of the task in the model, under names that cannot meet those of the adapter. */
private fun headerMeta(headers: Map<String, String>) = headers.mapKeys { (name, _) -> "header.$name" }

/** The pairs that have a value. */
internal fun metaOf(vararg pairs: Pair<String, String?>): Map<String, String> =
  pairs.mapNotNull { (key, value) -> value?.let { key to it } }.toMap()
