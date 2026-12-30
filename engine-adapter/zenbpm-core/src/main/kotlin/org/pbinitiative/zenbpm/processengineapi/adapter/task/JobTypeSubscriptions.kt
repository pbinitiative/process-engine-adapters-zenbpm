/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskType
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * The subscriptions of the job stream: one per job type, made from the subscriptions of the application, see decision 8 in the repository's
 * DECISIONS.md.
 *
 * Every change goes through [update], one after another, and each reads the repository anew. So whichever comes last is right, and a late one
 * cannot subscribe a type again that was unsubscribed meanwhile.
 */
internal class JobTypeSubscriptions(
  private val stream: ZenBpmJobStream,
  private val repository: SubscriptionRepository,
  private val configuration: ServiceTaskDeliveryConfiguration,
  timer: DeliveryTimer,
) {

  /** The slots of the engine that the cap of a type is raised by. */
  val heldSlots = HeldSlots(timer, ::update)

  private class LockTime(val current: Duration, val before: Duration, val changedAt: Instant)

  // Guards the rest, and holds while the stream is told, which only hands the change over.
  private val changes = Any()
  private val lockTimes = HashMap<String, LockTime>()
  private var closed = false
  private var tooManyReported = false

  fun updateAll() = externalSubscriptions().mapNotNull { it.taskDescriptionKey }.distinct().forEach(::update)

  fun update(jobType: String): Unit = synchronized(changes) {
    if (closed) return
    val subscriptions = externalSubscriptions().filter { it.taskDescriptionKey == jobType }
    if (subscriptions.isEmpty()) return stream.unsubscribe(jobType)
    // The engine keeps one lock time per type.
    val lockTime = subscriptions.maxOf { workerLockDuration(it.restrictions) ?: configuration.lockTime }
    remember(jobType, lockTime)
    val cap = configuration.maxActiveJobs + heldSlots.of(jobType)
    if (cap > MAX_ACTIVE_JOBS_OF_THE_ENGINE && !tooManyReported) {
      tooManyReported = true
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-129: The engine is asked for $cap active jobs of the type '$jobType', and allows $MAX_ACTIVE_JOBS_OF_THE_ENGINE unless it was configured otherwise. When " +
          "that many tasks are open, no further one arrives. This is said once."
      }
    }
    stream.subscribe(jobType, lockTime, cap)
  }

  /** The lock of a job that has just arrived, counted on the clock of this machine from its receipt. */
  fun lockOf(job: WaitingJobRef): JobLock = synchronized(changes) {
    val time = lockTimes[job.type]
    when {
      time == null -> JobLock(job.receivedAt + configuration.lockTime, configuration.lockTime)
      // It may have been on its way when the lock time changed, and nothing in it says which one it has.
      job.receivedAt < time.changedAt + SETTLING -> JobLock(job.receivedAt + minOf(time.current, time.before), time.current)
      else -> JobLock(job.receivedAt + time.current, time.current)
    }
  }

  /** Unsubscribes every type. Nothing is subscribed after that. */
  fun close(): Unit = synchronized(changes) {
    if (closed) return
    closed = true
    // Those of the repository may be gone already.
    lockTimes.keys.forEach(stream::unsubscribe)
  }

  private fun remember(jobType: String, lockTime: Duration) {
    val last = lockTimes[jobType]
    if (last?.current == lockTime) return
    val now = Instant.now()
    val before = when {
      last == null -> lockTime
      now < last.changedAt + SETTLING -> minOf(last.current, last.before)
      else -> last.current
    }
    lockTimes[jobType] = LockTime(lockTime, before, now)
  }

  private fun externalSubscriptions(): List<TaskSubscriptionHandle> = repository.getTaskSubscriptions().filter { it.taskType == TaskType.EXTERNAL }

  private companion object {
    /** How long after a change of the lock time a job may still arrive with the one before. */
    val SETTLING: Duration = Duration.ofSeconds(10)

    /** Its default, which it lowers a higher number to without saying so. */
    const val MAX_ACTIVE_JOBS_OF_THE_ENGINE = 1000
  }
}
