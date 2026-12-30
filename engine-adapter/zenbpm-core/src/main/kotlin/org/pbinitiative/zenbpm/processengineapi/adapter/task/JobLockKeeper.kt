/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.TaskInformation
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

private val logger = KotlinLogging.logger {}

/**
 * Keeps every job locked that this application instance holds, from its receipt until its task ends, see decision 9 in the repository's
 * DECISIONS.md.
 *
 * A round for one job reads it and extends its lock, when half of the lock is over. It runs on a thread of its own, so that a call the engine
 * does not answer holds up no other job.
 *
 * @param streamIsConnected whether the engine can deliver to this application instance at the moment
 * @param maxLockTime how long a task may stay open. After that it is given up, and the engine delivers it again.
 */
internal class JobLockKeeper(
  private val calls: EngineCalls,
  private val openDeliveries: OpenDeliveries,
  private val clientId: String,
  private val maxLockTime: Duration,
  private val timer: DeliveryTimer,
  private val streamIsConnected: () -> Boolean,
) {

  // Of the engine as a whole, so that an outage is one warning and not one per task.
  private val away = AtomicBoolean()
  private val withoutToken = AtomicBoolean()

  /** From now on the lock of this delivery is kept. Called again when a repeat renewed the delivery, whose lock is another one then. */
  fun keep(delivery: OpenDelivery) = next(delivery, 0, untilHalfOf(delivery))

  private fun next(delivery: OpenDelivery, failures: Int, pause: Duration) {
    val left = untilMaximumOf(delivery)
    // Past the maximum only a command of the application keeps the task open, and that is over soon.
    val soon = if (left > Duration.ZERO) minOf(pause, left) else minOf(pause, COMMAND_PAUSE)
    delivery.nextRound(timer.later(soon) { inBackground("lock") { round(delivery, failures) } })
  }

  private fun round(delivery: OpenDelivery, failures: Int) {
    if (timer.stopped || !delivery.isOpen) return
    if (untilMaximumOf(delivery) <= Duration.ZERO && givenUp(delivery)) return
    // Read first: the engine extends the lock of a job that was terminated as well, and that holds its slot for longer.
    val state = state(delivery)
    if (state?.hasEnded == true) return jobEnded(delivery, state)
    val token = delivery.token ?: return withoutToken(delivery)
    val sent = Instant.now()
    try {
      calls.once { extendLock(delivery.key, delivery.lockTime, clientId, token) }
    } catch (e: ZenBpmException.LockLost) {
      return lost(delivery, token)
    } catch (e: Exception) {
      return tryAgain(delivery, failures, e)
    }
    if (away.compareAndSet(true, false)) logger.info { "PROCESS-ENGINE-ZENBPM-122: The locks of the service tasks are extended again." }
    // Counted from before the call, and on the clock of this machine: the engine's lockUntil is on another one.
    delivery.lockExtended(token, sent + delivery.lockTime)
    next(delivery, 0, untilHalfOf(delivery))
  }

  /** `null` when nobody can tell. That is no reason to give a task up, and none to stop extending its lock. */
  private fun state(delivery: OpenDelivery): JobState? = try {
    calls.once { job(delivery.key) }?.state
  } catch (e: Exception) {
    logger.debug { "PROCESS-ENGINE-ZENBPM-123: The job ${delivery.key} could not be read: ${e.message}" }
    null
  }

  private fun givenUp(delivery: OpenDelivery): Boolean {
    val ending = delivery.endUnlessCommanded(TaskInformation.DELETE, lockRemains = true) ?: return false
    logger.warn {
      "PROCESS-ENGINE-ZENBPM-124: The service task ${delivery.taskId} of type '${delivery.type}' was open for $maxLockTime and is given up. The engine delivers it again when its " +
        "lock lapsed."
    }
    openDeliveries.conclude(ending)
    return true
  }

  private fun jobEnded(delivery: OpenDelivery, state: JobState) {
    // Completed by somebody else is what the application would have asked for.
    val reason = if (state == JobState.COMPLETED) TaskInformation.COMPLETE else TaskInformation.DELETE
    // Only a completion gives the lock back. A failure does when it names the delivery, and that of somebody else does not.
    val ending = delivery.endUnlessCommanded(reason, lockRemains = state != JobState.COMPLETED) ?: return later(delivery)
    logger.info { "PROCESS-ENGINE-ZENBPM-125: The job of the service task ${delivery.taskId} of type '${delivery.type}' is ${state.wireName}, so the task has ended." }
    openDeliveries.conclude(ending)
  }

  /**
   * The lock is lost, and that has two causes. Either the job went to somebody else, or the stream broke, which makes the engine give up every lock:
   * then the job comes again as soon as the stream is back, and the work is still in hand. So the delivery stays open for a repeat to renew it, for
   * as long as the stream is away and a short time after that.
   */
  private fun lost(delivery: OpenDelivery, token: Long, connectedSince: Instant? = null) {
    if (timer.stopped || !delivery.isOpen) return
    // A repeat was adopted. The plan of its round may have been replaced by this one.
    if (delivery.token != token) return keep(delivery)
    if (untilMaximumOf(delivery) <= Duration.ZERO && givenUp(delivery)) return
    val since = if (streamIsConnected()) connectedSince ?: Instant.now() else null
    if (since != null && since + REPEAT_COMES < Instant.now() && lostForGood(delivery, token)) return
    delivery.nextRound(timer.later(REPEAT_PAUSE) { inBackground("lock") { lost(delivery, token, since) } })
  }

  /** `false` when a command decides, or when the job came again while it was read. */
  private fun lostForGood(delivery: OpenDelivery, token: Long): Boolean {
    val completed = state(delivery) == JobState.COMPLETED
    val ending = delivery.endUnlessCommandedOrRenewed(if (completed) TaskInformation.COMPLETE else TaskInformation.DELETE, token) ?: return false
    logger.warn { "PROCESS-ENGINE-ZENBPM-126: The lock of the service task ${delivery.taskId} of type '${delivery.type}' is lost, and the job did not come again. Somebody else has it." }
    openDeliveries.conclude(ending)
    return true
  }

  /** The end of the lock on our clock does not prove that it is lost, so this goes on after it. */
  private fun tryAgain(delivery: OpenDelivery, failures: Int, cause: Exception) {
    if (timer.stopped) return
    if (away.compareAndSet(false, true)) {
      logger.warn { "PROCESS-ENGINE-ZENBPM-127: The lock of the service task ${delivery.taskId} could not be extended, and that is tried again. Until it works, other locks fail silently: ${cause.message}" }
    }
    val longest = minOf(delivery.lockTime.dividedBy(8), LONGEST_PAUSE)
    next(delivery, failures + 1, maxOf(SHORTEST_PAUSE, minOf(SHORTEST_PAUSE.multipliedBy(1L shl minOf(failures, 10)), longest)))
  }

  private fun withoutToken(delivery: OpenDelivery) {
    if (withoutToken.compareAndSet(false, true)) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-128: The service task ${delivery.taskId} came without a delivery token, as from an engine that is being upgraded. Its lock cannot be extended, so it " +
          "is delivered again when it is open for longer than ${delivery.lockTime}. This is said once."
      }
    }
    val left = Duration.between(Instant.now(), delivery.lockEnd)
    if (left > Duration.ZERO) return next(delivery, 0, left)
    openDeliveries.conclude(delivery.endUnlessCommanded(TaskInformation.DELETE) ?: return later(delivery))
  }

  /** A command of the application is under way, or the delivery has ended. The command decides, and soon we know. */
  private fun later(delivery: OpenDelivery) = next(delivery, 0, COMMAND_PAUSE)

  private fun untilHalfOf(delivery: OpenDelivery) = Duration.between(Instant.now(), delivery.lockEnd).dividedBy(2).coerceAtLeast(Duration.ZERO)

  /** Somebody who asks for a longer lock than the maximum gets it. */
  private fun untilMaximumOf(delivery: OpenDelivery) =
    Duration.between(Instant.now(), delivery.receivedAt + maxOf(maxLockTime, delivery.lockTime)).coerceAtLeast(Duration.ZERO)

  private companion object {
    val SHORTEST_PAUSE: Duration = Duration.ofMillis(50)
    val LONGEST_PAUSE: Duration = Duration.ofSeconds(5)
    val COMMAND_PAUSE: Duration = Duration.ofSeconds(1)
    val REPEAT_PAUSE: Duration = Duration.ofMillis(250)

    /** What the engine may take to deliver again after the stream is back. */
    val REPEAT_COMES: Duration = Duration.ofSeconds(5)
  }
}
