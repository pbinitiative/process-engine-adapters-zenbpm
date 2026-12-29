/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** The lock of a job as this application instance counts it: until [end], extended by [time] at a time. */
internal class JobLock(val end: Instant, val time: Duration)

/** A task and the subscription whose handler got it. */
internal class DeliveredTask(val subscription: TaskSubscriptionHandle, val information: TaskInformation)

/**
 * A job this application instance holds, from its receipt until the task ends for the application, see decision 40 in the repository's
 * DECISIONS.md. The stream, the thread of the handler and others act on it at the same time. Each method is one atomic step, and of all that
 * want to end the delivery, one gets the [Ending].
 *
 * @param previous done when the delivery before this one is over for the application. The handler is not called earlier.
 */
internal class OpenDelivery(
  job: WaitingJobRef,
  lock: JobLock,
  private val clientId: String,
  private val repository: SubscriptionRepository,
  val previous: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit),
) {

  val key: Long = job.key
  val type: String = job.type
  private val attempt = job.attempt

  /** Done when the application has heard the last of this delivery. */
  val over = CompletableFuture<Unit>()

  private val state = ReentrantLock()
  private var token = job.deliveryToken
  private var lock = lock
  private var task: DeliveredTask? = null
  private var ended = false

  val taskId: String get() = "$key"

  val isOpen: Boolean get() = state.withLock { !ended }

  val lockEnd: Instant get() = state.withLock { lock.end }

  /**
   * Takes a further delivery of the same job as a renewal of this one: the same attempt means that the engine only lost the lock, and the
   * work is still in hand. `false` when this delivery has ended or the engine counted a failure, so that the job has to be delivered anew.
   */
  fun adopt(repeat: WaitingJobRef, lock: JobLock): Boolean = state.withLock {
    if (ended || repeat.attempt != attempt) return false
    token = repeat.deliveryToken
    this.lock = lock
    true
  }

  /** The handler is about to be called with [task]. `false` when the delivery ended before, and then it must not be. */
  fun begin(task: DeliveredTask): Boolean = state.withLock {
    if (ended) return false
    this.task = task
    repository.activateSubscriptionForTask(taskId, task.subscription)
    true
  }

  /** The failure in the name of this delivery, so that it counts once and frees the lock of this delivery and of no other. */
  fun named(failure: JobFailure): JobFailure = state.withLock { failure.copy(clientId = clientId, deliveryToken = token) }

  /**
   * Ends the delivery for the application.
   *
   * @param reason of the termination, as in [TaskInformation]
   * @return what is left to do, for exactly one caller, and `null` for every other
   */
  fun end(reason: String): Ending? = state.withLock { endNow(reason) }

  /** As [end], unless a repeat with another token than that of [failure] was adopted meanwhile. */
  fun endUnlessRenewed(reason: String, failure: JobFailure): Ending? =
    state.withLock { if (failure.deliveryToken == token) endNow(reason) else null }

  /** Ends the delivery because the engine handed the job out anew. */
  fun endBySuccessor(): Ending? = end(TaskInformation.DELETE)

  private fun endNow(reason: String): Ending? {
    if (ended) return null
    ended = true
    task?.let { repository.deactivateSubscriptionForTask(taskId) }
    return Ending(this, task, reason)
  }
}

/** The end of a [delivery], to be told to the application. [task] is `null` when the handler was never called, and nobody is told then. */
internal class Ending(val delivery: OpenDelivery, val task: DeliveredTask?, val reason: String)
