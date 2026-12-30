/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * The user tasks this application instance knows, by task id. Their delivery, their completion and their modification share one, see decision 17 in the
 * repository's DECISIONS.md.
 *
 * @param subscriptionRepository the one the tasks are delivered to. It is told which subscription a task is delivered to.
 */
class OpenUserTasks internal constructor(private val subscriptionRepository: SubscriptionRepository, private val clock: Clock) {

  constructor(subscriptionRepository: SubscriptionRepository) : this(subscriptionRepository, Clock.systemUTC())

  private val tasks = ConcurrentHashMap<Long, OpenUserTask>()

  // How many looks have begun. Only the look counts.
  @Volatile
  private var looks = 0L

  internal val isEmpty: Boolean get() = tasks.isEmpty()

  /** A look begins, and gets its number. */
  internal fun beginLook(): Long = ++looks

  internal operator fun get(jobKey: Long): OpenUserTask? = tasks[jobKey]

  /** The task of a job a look found. */
  internal fun found(jobKey: Long): OpenUserTask = tasks.computeIfAbsent(jobKey) { OpenUserTask(jobKey, subscriptionRepository, looks) }

  /** What it means that a [look] lists this [task] as active. */
  internal fun listed(task: OpenUserTask, look: Long): Listed = task.listed(look, clock.instant())

  /** The tasks a look did not list. One that could not be read at an earlier look comes late, so that it keeps no other one away. */
  internal fun notListed(jobs: Set<Long>): List<OpenUserTask> = tasks.values.filter { it.key !in jobs }.sortedBy { it.unreadAt }

  /** This complete [look] does not list a [task] that is not open here. */
  internal fun missed(task: OpenUserTask, look: Long) {
    tasks.computeIfPresent(task.key) { _, known -> known.takeUnless { it.missed(look) } }
  }

  /**
   * Ends a task, and tells the application on this thread. What the termination handler throws is logged and changes nothing.
   *
   * @param final whether the job can never be active again
   */
  internal fun end(task: OpenUserTask, reason: String, final: Boolean) {
    val termination = task.end(reason, final, looks, clock.instant()) ?: return
    try {
      termination.task.subscription.termination.accept(termination.task.information.withReason(reason))
    } catch (e: Throwable) {
      logger.error(e) { "PROCESS-ENGINE-ZENBPM-144: The termination handler of the user task ${task.taskId} failed. The task has ended all the same." }
    }
  }

  /** The delivery of user tasks has stopped: nobody is told what becomes of the tasks. */
  internal fun forget() {
    tasks.values.forEach { it.forget() }
    tasks.clear()
  }
}
