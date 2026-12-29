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

/** What the application learns of a service task besides its payload. */
internal fun WaitingJobRef.toTaskInformation(): TaskInformation = TaskInformation(
  taskId = "$key",
  meta = headerMeta(headers) + metaOf(
    CommonRestrictions.ACTIVITY_ID to elementId,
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
