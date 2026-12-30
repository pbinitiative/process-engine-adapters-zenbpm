/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskInformation
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What this application instance knows of a user task, see decision 17 in the repository's DECISIONS.md. The look, which also runs the handlers, and the commands of
 * the application act on it at the same time. Each method is one atomic step.
 */
internal class OpenUserTask(val key: Long, private val repository: SubscriptionRepository) {

  private val state = ReentrantLock()

  // The last delivery the application has seen. Its handler may have thrown, and may have stored the task before that.
  private var delivered: DeliveredTask? = null

  // The subscription that was chosen last. Its handler was not called yet when something kept the payload from being read.
  private var chosen: TaskSubscriptionHandle? = null

  // The reason of a delivery that was begun and did not come to its end.
  private var owed: String? = null

  // Failures in a row, and the look the task is offered at again.
  private var failures = 0
  private var offeredAt = 0L

  private var forgotten = false

  val taskId: String get() = "$key"

  /** Who the task belongs to while that subscription lasts. */
  val subscription: TaskSubscriptionHandle? get() = state.withLock { chosen }

  /** Whether the task waits out a pause at this [look]. */
  fun isPaused(look: Long): Boolean = state.withLock { look < offeredAt }

  /**
   * Whether the application has to hear of the task, and why. From here on that is owed until [handlerReturned] says that it was done.
   *
   * @param subscription the one whose handler gets it. Another one than before gets the task as a new one.
   * @param assignee who the look found the task assigned to
   * @return the reason, as in [TaskInformation], or `null` when there is nothing to tell
   */
  fun due(subscription: TaskSubscriptionHandle, assignee: String?): String? = state.withLock {
    if (forgotten) return null
    // Two subscriptions can be equal, and each is one of its own.
    val new = delivered?.subscription !== subscription
    val reason = when {
      new || owed == TaskInformation.CREATE -> TaskInformation.CREATE
      delivered?.information?.meta?.get(ASSIGNEE) != assignee -> TaskInformation.ASSIGN
      else -> owed
    }
    if (chosen !== subscription) {
      failures = 0
      offeredAt = 0
    }
    chosen = subscription
    reason.also { owed = it }
  }

  /** The handler is about to be called with [task]. `false` when it must not be any more. */
  fun begin(task: DeliveredTask): Boolean = state.withLock {
    if (forgotten) return false
    delivered = task
    repository.activateSubscriptionForTask(taskId, task.subscription)
    true
  }

  /** The handler got what was owed. */
  fun handlerReturned(): Unit = state.withLock {
    owed = null
    failures = 0
  }

  /**
   * The delivery failed at this [look]. It is still owed, and the task is offered again at the next look, then after two more, and so on: the pause doubles up to
   * [LONGEST_PAUSE] looks.
   *
   * @return for how many looks it waits
   */
  fun failed(look: Long): Long = state.withLock {
    val pause = minOf(1L shl minOf(failures++, 30), LONGEST_PAUSE)
    offeredAt = look + pause
    pause
  }

  /** The delivery has stopped. Nobody is told anything of the task any more. */
  fun forget(): Unit = state.withLock {
    if (forgotten) return
    forgotten = true
    if (delivered != null) repository.deactivateSubscriptionForTask(taskId)
  }

  internal companion object {
    /** With a look every five seconds that is a little more than five minutes. */
    const val LONGEST_PAUSE = 64L
  }
}
