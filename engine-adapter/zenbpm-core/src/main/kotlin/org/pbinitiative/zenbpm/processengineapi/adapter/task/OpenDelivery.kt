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
import java.util.concurrent.ScheduledFuture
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
 * @param fail fails the task because of what its handler threw, and must not block
 */
internal class OpenDelivery(
  job: WaitingJobRef,
  lock: JobLock,
  private val clientId: String,
  private val repository: SubscriptionRepository,
  private val slots: HeldSlots,
  val previous: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit),
  private val fail: (OpenDelivery, Throwable) -> Unit,
) {

  val key: Long = job.key
  val type: String = job.type
  val receivedAt: Instant = job.receivedAt
  private val attempt = job.attempt

  /** Done when the application has heard the last of this delivery. */
  val over = CompletableFuture<Unit>()

  private val state = ReentrantLock()
  private var lock = lock
  private var round: ScheduledFuture<*>? = null
  private var holdsSlot = false
  private var task: DeliveredTask? = null
  private var ended = false
  private var forgotten = false

  // Commands of the application whose answer has not come.
  private var commands = 0

  // The end of a delivery that was over while such a command was under way. The command tells the reason.
  private var undecided: Ending? = null

  // What the handler threw, for as long as such a command may still end the task.
  private var thrown: Throwable? = null

  val taskId: String get() = "$key"

  val isOpen: Boolean get() = state.withLock { !ended }

  /** Of the latest delivery the engine made. `null` only from an engine that is being upgraded. */
  var token: Long? = job.deliveryToken
    get() = state.withLock { field }
    private set

  val lockEnd: Instant get() = state.withLock { lock.end }

  val lockTime: Duration get() = state.withLock { lock.time }

  /**
   * Takes a further delivery of the same job as a renewal of this one: the same attempt means that the engine only lost the lock, and the
   * work is still in hand. `false` when this delivery has ended or the engine counted a failure, so that the job has to be delivered anew.
   */
  fun adopt(repeat: WaitingJobRef, lock: JobLock): Boolean = state.withLock {
    if (ended || forgotten || repeat.attempt != attempt) return false
    token = repeat.deliveryToken
    this.lock = lock
    true
  }

  /** The handler is about to be called with [task]. `false` when the delivery ended before, and then it must not be. */
  fun begin(task: DeliveredTask): Boolean = state.withLock {
    if (ended || forgotten) return false
    this.task = task
    repository.activateSubscriptionForTask(taskId, task.subscription)
    true
  }

  /** The engine extended the lock of the delivery with this [token], which may not be the current one any more. */
  fun lockExtended(token: Long, end: Instant) = state.withLock {
    if (token == this.token) lock = JobLock(end, lock.time)
  }

  /** When the lock is looked after next. It takes the place of an earlier plan, and ends with the delivery. */
  fun nextRound(planned: ScheduledFuture<*>?): Unit = state.withLock {
    round?.cancel(false)
    round = planned
    if (ended) planned?.cancel(false)
  }

  /** The handler is done, and the task may stay open for long. From now on its slot at the engine is not one of those that work goes on in. */
  fun handlerReturned() = state.withLock {
    if (!ended && !holdsSlot) {
      holdsSlot = true
      slots.take(type)
    }
  }

  /**
   * The application sent a command for this task. Until [commandEnded] the command decides what becomes of the task: the engine may have carried it
   * out already.
   */
  fun commandBegins(): Unit = state.withLock { commands++ }

  /**
   * The command was answered, or never ran. If it ended the task, that is done already.
   *
   * @return the end of a delivery that was over before, when this was the last command that could have told another reason
   */
  fun commandEnded(): Ending? {
    val cause = state.withLock {
      commands--
      if (commands > 0) return null
      if (ended) return undecided.also { undecided = null }
      thrown.also { thrown = null }
    }
    cause?.let { fail(this, it) }
    return null
  }

  /** The handler threw. The task fails now, or when a command that is under way did not end it, or not at all. */
  fun handlerThrew(cause: Throwable): Consequence {
    val consequence = state.withLock {
      when {
        ended -> Consequence.NONE
        commands > 0 -> Consequence.LATER.also { thrown = cause }
        else -> Consequence.FAILS
      }
    }
    if (consequence == Consequence.FAILS) fail(this, cause)
    return consequence
  }

  /** The failure in the name of this delivery, so that it counts once and frees the lock of this delivery and of no other. */
  fun named(failure: JobFailure): JobFailure = state.withLock { failure.copy(clientId = clientId, deliveryToken = token) }

  /**
   * Ends the delivery for the application. While a command of the application is under way, its answer tells the reason, so the rest is left to
   * [endByCommand] and [commandEnded].
   *
   * @param reason of the termination, as in [TaskInformation]
   * @param lockRemains whether the engine keeps the job locked until its lock lapses, and counts it for as long
   * @return what is left to do, for exactly one caller, and `null` for every other
   */
  fun end(reason: String, lockRemains: Boolean = false): Ending? = state.withLock { endNow(reason, lockRemains)?.unlessCommanded() }

  /**
   * As [end], for a command of the application, whose answer told that the task has ended. One that was refused does not know how: another command that is still under way may have ended the task, and tells
   * it. So its end waits for the last of them, see [commandEnded].
   */
  fun endByCommand(reason: String, lockRemains: Boolean = false): Ending? = state.withLock {
    val ending = undecided?.let { Ending(this, it.task, reason) } ?: endNow(reason, lockRemains)
    val waits = ending?.task != null && reason != TaskInformation.COMPLETE && commands > 1
    undecided = if (waits) ending else null
    if (waits) null else ending
  }

  /** As [end], unless a command of the application is under way. Then the delivery goes on until that is answered. */
  fun endUnlessCommanded(reason: String, lockRemains: Boolean = false): Ending? = state.withLock { if (commands > 0) null else endNow(reason, lockRemains) }

  /** As [endUnlessCommanded], and also not when a repeat with another token than the [lost] one was adopted meanwhile. */
  fun endUnlessCommandedOrRenewed(reason: String, lost: Long): Ending? = state.withLock { if (commands > 0 || lost != token) null else endNow(reason) }

  /** As [end], unless a repeat with another token than that of [failure] was adopted meanwhile. */
  fun endUnlessRenewed(reason: String, failure: JobFailure, lockRemains: Boolean): Ending? =
    state.withLock { if (failure.deliveryToken == token) endNow(reason, lockRemains)?.unlessCommanded() else null }

  /** Whether a repeat was adopted after [failure] was named. */
  fun wasRenewedSince(failure: JobFailure): Boolean = state.withLock { !ended && failure.deliveryToken != token }

  /** Whether the delivery that [failure] names is over, or was renewed by a repeat. */
  fun isPast(failure: JobFailure): Boolean = state.withLock { ended || failure.deliveryToken != token }

  /**
   * From now on nobody is told what becomes of the task, and no repeat renews it. A command of the application still finds the delivery, and
   * names it: a failure without a name would count against whoever has the task by then.
   */
  fun forget(): Unit = state.withLock {
    if (ended || forgotten) return
    forgotten = true
    round?.cancel(false)
    task?.let { repository.deactivateSubscriptionForTask(taskId) }
  }

  /** The engine kept the job of a delivery that ended here, because it did not take the call that was to give it back. */
  fun lockRemained() = slots.takeUntil(type, lockEnd)

  private fun endNow(reason: String, lockRemains: Boolean = false): Ending? {
    if (ended) return null
    ended = true
    round?.cancel(false)
    if (holdsSlot) slots.release(type)
    if (lockRemains) slots.takeUntil(type, lock.end)
    // Another delivery of the task may be the active one by now.
    if (forgotten) return Ending(this, null, reason)
    task?.let { repository.deactivateSubscriptionForTask(taskId) }
    return Ending(this, task, reason)
  }

  /** Nobody is told of a task whose handler was not called, so its end needs no reason. */
  private fun Ending.unlessCommanded(): Ending? = if (commands > 0 && task != null) null.also { undecided = this } else this
}

/** What becomes of a task whose handler threw. */
internal enum class Consequence { FAILS, LATER, NONE }

/** The end of a [delivery], to be told to the application. [task] is `null` when the handler was never called, and nobody is told then. */
internal class Ending(val delivery: OpenDelivery, val task: DeliveredTask?, val reason: String)
