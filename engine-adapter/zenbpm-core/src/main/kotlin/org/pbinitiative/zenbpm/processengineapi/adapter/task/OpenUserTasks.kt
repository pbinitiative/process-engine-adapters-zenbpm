/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.task.TaskInformation
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * The user tasks this application instance knows, by task id. Their delivery, their completion and their modification share one, see decision 17 in the
 * repository's DECISIONS.md.
 *
 * @param subscriptionRepository the one the tasks are delivered to. It is told which subscription a task is delivered to.
 * @param keepsAll keeps what is remembered of a task until the delivery is closed, also when no look comes by that clears it up, or none that lists the task. For somebody who
 *   lives as briefly as a test, and reads tasks without a delivery of theirs, see [TaskSnapshots].
 */
class OpenUserTasks internal constructor(private val subscriptionRepository: SubscriptionRepository, private val clock: Clock, private val keepsAll: Boolean = false) {

  @JvmOverloads
  constructor(subscriptionRepository: SubscriptionRepository, keepsAll: Boolean = false) : this(subscriptionRepository, Clock.systemUTC(), keepsAll)

  private val tasks = ConcurrentHashMap<Long, OpenUserTask>()

  // How many looks have begun. Only the look counts.
  @Volatile
  private var looks = 0L

  // Whether a look comes by that clears up what is remembered.
  @Volatile
  private var watched = false

  internal val isEmpty: Boolean get() = tasks.isEmpty()

  /** Whether a look has nothing to do here. What is only kept, such as a task that got a command and no handler, needs none. */
  internal val needsNoLook: Boolean get() = if (keepsAll) tasks.values.none { it.isOpen } else isEmpty

  /** A look begins, and gets its number. */
  internal fun beginLook(): Long {
    watched = true
    return ++looks
  }

  internal operator fun get(jobKey: Long): OpenUserTask? = tasks[jobKey]

  /** The task of a job a look found. */
  internal fun found(jobKey: Long): OpenUserTask = tasks.computeIfAbsent(jobKey, ::newTask)

  private fun newTask(jobKey: Long) = OpenUserTask(jobKey, subscriptionRepository, looks)

  /** What it means that a [look] lists this [task] as active. */
  internal fun listed(task: OpenUserTask, look: Long): Listed = task.listed(look, now())

  /** The tasks a look did not list. One that could not be read at an earlier look comes late, so that it keeps no other one away. */
  internal fun notListed(jobs: Set<Long>): List<OpenUserTask> = tasks.values.filter { it.key !in jobs }.sortedBy { it.unreadAt }

  /** This complete [look] does not list a [task] that is not open here. */
  internal fun missed(task: OpenUserTask, look: Long) {
    tasks.computeIfPresent(task.key) { _, known -> known.takeUnless { it.missed(look) && !keepsAll } }
  }

  /**
   * Runs a [command] of the application for a task, known here or not. What it learns is remembered only while looks come by that clear it up, or when all is kept. Without them, as
   * with a delivery of the application's own, it would grow forever.
   */
  internal fun <T> during(jobKey: Long, command: (OpenUserTask) -> T): T {
    val task = checkNotNull(tasks.compute(jobKey) { _, known -> (known ?: newTask(jobKey)).also { it.commandBegins() } })
    try {
      return command(task)
    } finally {
      task.commandEnds(looks, now())?.let {
        tell(task, it)
        task.commandEnded()
      }
      if (!watched && !keepsAll) tasks.computeIfPresent(jobKey) { _, known -> known.takeIf { it.isCommanded } }
    }
  }

  /** The time as the state of the tasks counts it. */
  internal fun now(): Instant = clock.instant()

  /** A command of the application changed the payload of a task, see [OpenUserTask.payloadChanged]. */
  internal fun payloadChanged(task: OpenUserTask, removed: Set<String>, certain: Boolean) =
    task.payloadChanged(removed, certain, now() + SETTLED)

  /**
   * Ends a task because of a command of the application, and tells the application on this thread. While the handler of the task runs, the look tells it when that has returned:
   * the handler may wait for this very command.
   *
   * @param final whether the job can never be active again
   */
  internal fun end(task: OpenUserTask, reason: String, final: Boolean) {
    task.end(reason, final, looks, now())?.let { tell(task, it) }
  }

  /**
   * As [end], for a command that found the job waiting no more and did not end it. The job's [state] tells how it ended, or nothing does. While other commands for the task are
   * under way, the last of them ends it: one of them may be what ended the job.
   */
  internal fun endSeen(task: OpenUserTask, state: JobState?) = task.endSeen(
    if (state == JobState.COMPLETED) TaskInformation.COMPLETE else TaskInformation.DELETE, final = state == JobState.COMPLETED || state == JobState.TERMINATED,
  )

  /** As [end], for what a look found, unless a command is under way that may have ended the task and tells how. */
  internal fun endUnlessCommanded(task: OpenUserTask, reason: String, final: Boolean) {
    task.endUnlessCommanded(reason, final, looks, now())?.let { tell(task, it) }
  }

  /** The handler of a task runs no more. */
  internal fun handlerDone(task: OpenUserTask) {
    task.handlerDone()?.let { tell(task, it) }
  }

  /** What the termination handler throws is logged and changes nothing. */
  private fun tell(task: OpenUserTask, termination: Termination) {
    try {
      termination.task.subscription.termination.accept(termination.task.information.withReason(termination.reason))
    } catch (e: Throwable) {
      logger.error(e) { "PROCESS-ENGINE-ZENBPM-144: The termination handler of the user task ${task.taskId} failed. The task has ended all the same." }
    }
  }

  /** The delivery of user tasks has stopped: nobody is told what becomes of the tasks. */
  internal fun forget() {
    watched = false
    tasks.values.forEach { it.forget() }
    tasks.clear()
  }
}
