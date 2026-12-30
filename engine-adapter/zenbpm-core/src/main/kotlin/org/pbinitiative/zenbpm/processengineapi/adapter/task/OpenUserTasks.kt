/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import java.util.concurrent.ConcurrentHashMap

/**
 * The user tasks this application instance knows, by task id. Their delivery, their completion and their modification share one, see decision 17 in the
 * repository's DECISIONS.md.
 *
 * @param subscriptionRepository the one the tasks are delivered to. It is told which subscription a task is delivered to.
 */
class OpenUserTasks(private val subscriptionRepository: SubscriptionRepository) {

  private val tasks = ConcurrentHashMap<Long, OpenUserTask>()

  // How many looks have begun. Only the look counts.
  @Volatile
  private var looks = 0L

  internal val isEmpty: Boolean get() = tasks.isEmpty()

  /** A look begins, and gets its number. */
  internal fun beginLook(): Long = ++looks

  internal operator fun get(jobKey: Long): OpenUserTask? = tasks[jobKey]

  /** The task of a job a look found. */
  internal fun found(jobKey: Long): OpenUserTask = tasks.computeIfAbsent(jobKey) { OpenUserTask(jobKey, subscriptionRepository) }

  /** The delivery of user tasks has stopped: nobody is told what becomes of the tasks. */
  internal fun forget() {
    tasks.values.forEach { it.forget() }
    tasks.clear()
  }
}
