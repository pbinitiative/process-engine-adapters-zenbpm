/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.pbinitiative.zenbpm.processengineapi.adapter.command.LONGEST_TIME
import java.time.Duration

/** What a subscription can be restricted by. A key that is not here is refused when the application subscribes. */
internal val SUPPORTED_RESTRICTIONS: Set<String> = setOf(
  CommonRestrictions.PROCESS_INSTANCE_ID,
  CommonRestrictions.PROCESS_DEFINITION_ID,
  CommonRestrictions.PROCESS_DEFINITION_KEY,
  CommonRestrictions.BUSINESS_KEY,
  CommonRestrictions.ACTIVITY_ID,
  CommonRestrictions.ACTIVITY_INSTANCE_ID,
  CommonRestrictions.EXECUTION_ID,
  CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS,
  // Accepted and without effect, see decision 27 in the repository's DECISIONS.md.
  CommonRestrictions.TENANT_ID,
  CommonRestrictions.WITHOUT_TENANT_ID,
)

/** Accepted, and no reason to refuse a task. A user task has no lock, so the duration of one means nothing to it. */
private val WITHOUT_EFFECT_ON_MATCHING = setOf(
  CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS,
  CommonRestrictions.TENANT_ID,
  CommonRestrictions.WITHOUT_TENANT_ID,
)

/** What this subscription asks of a task, by the entry of its meta it is compared with. */
internal val TaskSubscriptionHandle.selection: Map<String, String> get() = restrictions - WITHOUT_EFFECT_ON_MATCHING

/** Whether the [task] is what the subscription is restricted to. Its type and its description key are compared elsewhere. */
internal fun TaskSubscriptionHandle.accepts(task: TaskInformation): Boolean = selection.all { (key, value) -> task.meta[key] == value }

/**
 * The lock time a subscription asks for, or `null` for the configured one. Every lock is lowered to a year, so that no sum of a time and a lock
 * leaves the range of a date; the engine lowers one far earlier.
 *
 * @throws IllegalArgumentException for a value that is no positive number
 */
internal fun workerLockDuration(restrictions: Map<String, String>): Duration? =
  restrictions[CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS]?.let { value ->
    val milliseconds = value.toLongOrNull()?.takeIf { it > 0 }
    requireNotNull(milliseconds) {
      "The restriction '${CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS}' has to be a positive number of milliseconds, and is '$value'."
    }
    minOf(Duration.ofMillis(milliseconds), LONGEST_TIME)
  }
