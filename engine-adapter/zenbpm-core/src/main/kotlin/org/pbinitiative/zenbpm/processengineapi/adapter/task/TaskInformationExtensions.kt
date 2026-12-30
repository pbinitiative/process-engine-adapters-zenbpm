/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef

/**
 * What the application learns of a service task besides its payload. A restriction of a subscription is compared with the entry of the same name.
 *
 * @param elementInstanceKey `null` when nobody asked for it
 */
internal fun WaitingJobRef.toTaskInformation(instance: OwningInstance, elementInstanceKey: Long?): TaskInformation = TaskInformation(
  taskId = "$key",
  meta = headerMeta(headers) + instance.meta() + metaOf(
    CommonRestrictions.ACTIVITY_ID to elementId,
    CommonRestrictions.ACTIVITY_INSTANCE_ID to elementInstanceKey?.toString(),
    CommonRestrictions.EXECUTION_ID to elementInstanceKey?.toString(),
    "topicName" to type,
    "creationDate" to "$createdAt",
    TaskInformation.RETRIES to "$retries",
  ),
)

/**
 * What the application learns of a user task besides its payload, see decision 21 in the repository's DECISIONS.md. The retries and the type of its job mean
 * nothing to a person, so they are not in it.
 *
 * @param instance `null` leaves out what only the process instance tells
 */
internal fun JobRef.toTaskInformation(instance: OwningInstance?): TaskInformation = TaskInformation(
  taskId = "$key",
  meta = headerMeta(taskHeaders) + instance?.meta().orEmpty() + metaOf(
    CommonRestrictions.ACTIVITY_ID to elementId,
    CommonRestrictions.ACTIVITY_INSTANCE_ID to "$elementInstanceKey",
    CommonRestrictions.EXECUTION_ID to "$elementInstanceKey",
    ASSIGNEE to assignedTo,
    "creationDate" to "$createdAt",
  ),
)

/** The entry of the meta that names who a user task is assigned to. */
internal const val ASSIGNEE = "assignee"

/** Who a job is assigned to, or `null`: the engine says nobody with an empty name as well. */
internal val JobRef.assignedTo: String? get() = assignee?.takeIf { it.isNotEmpty() }

internal val WaitingJobRef.isUserTask: Boolean get() = isUserTask(elementType, listenerEventType)

internal val JobRef.isUserTask: Boolean get() = isUserTask(elementType, listenerEventType)

// The job of an execution listener has the element type of its element.
private fun isUserTask(elementType: String, listenerEventType: String?) = elementType == "USER_TASK" && listenerEventType == null

private fun OwningInstance.meta() = metaOf(
  CommonRestrictions.PROCESS_INSTANCE_ID to "$key",
  CommonRestrictions.PROCESS_DEFINITION_KEY to bpmnProcessId,
  CommonRestrictions.PROCESS_DEFINITION_ID to "$processDefinitionKey",
  CommonRestrictions.BUSINESS_KEY to businessKey,
)

/** The headers of the task in the model, under names that cannot meet those of the adapter. */
private fun headerMeta(headers: Map<String, String>) = headers.mapKeys { (name, _) -> "header.$name" }

/** The pairs that have a value. */
internal fun metaOf(vararg pairs: Pair<String, String?>): Map<String, String> =
  pairs.mapNotNull { (key, value) -> value?.let { key to it } }.toMap()
