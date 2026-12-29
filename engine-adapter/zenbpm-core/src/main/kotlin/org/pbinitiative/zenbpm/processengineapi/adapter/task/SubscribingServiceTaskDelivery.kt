/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.impl.task.filterBySubscription
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskType
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private val logger = KotlinLogging.logger {}

/**
 * Delivers the service tasks of the job stream to the handlers of the application.
 *
 * Handlers run on a pool of their own, see decision 39 in the repository's DECISIONS.md, so a handler may wait for the completion of its own task. A
 * handler that throws fails its task, see decision 15 in the repository's DECISIONS.md. A job that no subscription accepts goes back to the engine
 * with a growing pause, see decision 10 in the repository's DECISIONS.md.
 *
 * @param stream not opened yet. This class opens and closes it.
 * @param clientId the one [stream] connects with
 * @param subscriptionRepository has to be safe for concurrent use, as [ConcurrentSubscriptionRepository] is
 * @param openDeliveries shared with the completion of service tasks
 */
class SubscribingServiceTaskDelivery @JvmOverloads constructor(
  private val stream: ZenBpmJobStream,
  private val calls: EngineCalls,
  private val clientId: String,
  private val subscriptionRepository: SubscriptionRepository,
  private val openDeliveries: OpenDeliveries,
  private val configuration: ServiceTaskDeliveryConfiguration = ServiceTaskDeliveryConfiguration(),
) : TaskSubscriptionListener, AutoCloseable {

  private val subscriptions = JobTypeSubscriptions(stream, subscriptionRepository, configuration)

  // A queue without a limit: how many jobs can wait in it is limited by what the stream asks the engine for.
  private val handlers = configuration.handlerThreads.let { threads ->
    ThreadPoolExecutor(threads, threads, 1, TimeUnit.MINUTES, LinkedBlockingQueue(), handlerThreads(), ThreadPoolExecutor.DiscardPolicy())
      .apply { allowCoreThreadTimeOut(true) }
  }

  // The job types a warning was written for.
  private val unmatchedTypes = ConcurrentHashMap.newKeySet<String>()
  private val userTaskTypes = ConcurrentHashMap.newKeySet<String>()

  @Volatile
  private var stopping = false

  /** Opens the stream, subscribed to the job types of the subscriptions there are. Tasks may arrive before this returns. */
  fun start() {
    subscriptions.updateAll()
    stream.open(::receive)
  }

  override fun subscriptionsChanged(subscription: TaskSubscriptionHandle) {
    if (subscription.taskType == TaskType.EXTERNAL) subscription.taskDescriptionKey?.let(subscriptions::update)
  }

  /**
   * Ends the delivery for good, see decision 30 in the repository's DECISIONS.md: unsubscribes every job type, waits for the handlers that run, and closes the stream last. A
   * job that still waits for a thread is not started, and a handler that throws from now on does not fail its task. The engine delivers whatever is open to
   * another application instance.
   */
  override fun close() {
    if (stopping) return
    stopping = true
    subscriptions.close()
    handlers.shutdown()
    if (!handlers.finishWithin(configuration.shutdownGrace)) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-105: ${handlers.activeCount} handlers of service tasks still run ${configuration.shutdownGrace} after the delivery was stopped. " +
          "Their tasks are delivered again, to another application instance or after the next start."
      }
    }
    stream.close()
  }

  // On the thread of the stream, which must not wait.
  private fun receive(job: WaitingJobRef) {
    if (stopping) return
    val lock = subscriptions.lockOf(job)
    val delivery = openDeliveries.receive(job, lock) { before ->
      OpenDelivery(job, lock, clientId, subscriptionRepository, before?.over ?: nothingBefore())
    } ?: return
    delivery.previous.thenRun { handlers.execute { handle(job, delivery) } }
  }

  private fun handle(job: WaitingJobRef, delivery: OpenDelivery) {
    if (stopping || !delivery.isOpen) return
    val subscription = subscriptionFor(job) ?: return handBack(job, delivery)
    val payload = try {
      job.inputVariables.filterBySubscription(subscription)
    } catch (e: Exception) {
      // Nobody could work on it, so it has to end as an incident somebody sees, and not to come back forever.
      return failed(delivery, e)
    }
    val task = DeliveredTask(subscription, job.toTaskInformation())
    if (!delivery.begin(task)) return
    logger.debug { "PROCESS-ENGINE-ZENBPM-106: Delivering the service task ${delivery.taskId} of type '${delivery.type}'." }
    try {
      subscription.action.accept(task.information.withReason(TaskInformation.CREATE), payload)
    } catch (e: Throwable) {
      failed(delivery, e)
    }
  }

  private fun subscriptionFor(job: WaitingJobRef): TaskSubscriptionHandle? {
    if (job.isUserTask) {
      if (userTaskTypes.add(job.type)) {
        logger.warn {
          "PROCESS-ENGINE-ZENBPM-107: The job type '${job.type}', which the application subscribed to for service tasks, has user tasks as well, such as '${job.elementId}'. No " +
            "handler of service tasks gets them, and each goes back to the engine again and again. Give them a job type of their own. This is said once per job type."
        }
      }
      return null
    }
    return subscriptionRepository.getTaskSubscriptions().firstOrNull { it.taskType == TaskType.EXTERNAL && it.taskDescriptionKey == job.type && it.accepts(job) }
  }

  private val WaitingJobRef.isUserTask get() = elementType == USER_TASK && listenerEventType == null

  private fun TaskSubscriptionHandle.accepts(job: WaitingJobRef) = restrictions.all { (key, value) ->
    when (key) {
      CommonRestrictions.ACTIVITY_ID -> value == job.elementId
      in WITHOUT_EFFECT_ON_MATCHING -> true
      else -> false
    }
  }

  // The threads of the handlers do not wait for the engine to take a failure: it may be away.

  private fun handBack(job: WaitingJobRef, delivery: OpenDelivery) {
    delivery.end(TaskInformation.DELETE)?.let(openDeliveries::conclude) ?: return
    if (stopping) return
    val pause = unmatchedPause(job.attempt, configuration.unmatchedMaxBackoff)
    logger.debug { "PROCESS-ENGINE-ZENBPM-108: No subscription accepts the job ${job.key} of type '${job.type}'. It goes back to the engine for $pause." }
    if (!job.isUserTask && unmatchedTypes.add(job.type)) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-109: No subscription of the application accepts the job ${job.key} of type '${job.type}', and it goes back to the engine for another worker, with " +
          "its retries unchanged. If this goes on, another application shares the job type, or a restriction is wrong. This is said once per job type."
      }
    }
    val failure = delivery.named(JobFailure("No subscription of the application '$clientId' accepts this job.", retries = job.retries, retryBackoff = pause))
    inBackground("hand-back") {
      try {
        calls.call(delivery::lockEnd) { failJob(delivery.key, failure) }
      } catch (e: ZenBpmException.Gone) {
        logger.debug { "PROCESS-ENGINE-ZENBPM-110: The job ${job.key} need not go back to the engine: ${e.message}" }
      } catch (e: RuntimeException) {
        logger.warn { "PROCESS-ENGINE-ZENBPM-111: The job ${job.key} of type '${job.type}', which no subscription accepts, could not go back to the engine. Its lock lapses at ${delivery.lockEnd}: ${e.message}" }
      }
    }
  }

  private fun failed(delivery: OpenDelivery, cause: Throwable) {
    if (stopping) {
      logger.warn(cause) { "PROCESS-ENGINE-ZENBPM-112: The handler of the service task ${delivery.taskId} failed after the delivery was stopped. The task is not failed, and is delivered again." }
      return
    }
    logger.error(cause) { "PROCESS-ENGINE-ZENBPM-113: The handler of the service task ${delivery.taskId} of type '${delivery.type}' failed, and so does the task." }
    inBackground("failure") { fail(delivery, JobFailure(cause.describe(), retryBackoff = configuration.retryTimeout)) }
  }

  private tailrec fun fail(delivery: OpenDelivery, failure: JobFailure) {
    val named = delivery.named(failure)
    val ending = try {
      calls.call(delivery::lockEnd) { failJob(delivery.key, named) }
      delivery.end(TaskInformation.DELETE)
    } catch (e: RuntimeException) {
      // Without the failure the lock lapses, and the job comes again with the same attempt. Nobody works on it any more, so that has to be a new delivery.
      val ending = delivery.endUnlessRenewed(TaskInformation.DELETE, named)
      if (ending != null) logger.warn { "PROCESS-ENGINE-ZENBPM-114: The service task ${delivery.taskId} could not be failed. If it is still open, it is delivered again when its lock lapsed: ${e.message}" }
      ending
    }
    if (ending != null) return openDeliveries.conclude(ending)
    // A repeat was adopted just then, and the engine refused the failure of the delivery before it.
    if (delivery.isOpen) fail(delivery, failure)
  }

  private fun handlerThreads(): (Runnable) -> Thread {
    val number = AtomicInteger()
    return { Thread(it, "zenbpm-handler-${number.incrementAndGet()}").apply { isDaemon = true } }
  }

  private fun ThreadPoolExecutor.finishWithin(time: Duration): Boolean = try {
    awaitTermination(time.toNanos(), TimeUnit.NANOSECONDS)
  } catch (e: InterruptedException) {
    Thread.currentThread().interrupt()
    isTerminated
  }

  private companion object {
    const val USER_TASK = "USER_TASK"
    val WITHOUT_EFFECT_ON_MATCHING = setOf(
      CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS,
      CommonRestrictions.TENANT_ID,
      CommonRestrictions.WITHOUT_TENANT_ID,
    )
  }
}

private fun nothingBefore() = CompletableFuture.completedFuture(Unit)

private fun Throwable.describe() = listOfNotNull(javaClass.name, message).joinToString(": ")

/** How long a job that nobody accepted stays away: a second for its first ten attempts, then twice as long each time, up to [longest]. */
internal fun unmatchedPause(attempt: Int, longest: Duration): Duration {
  val doublings = (attempt - ATTEMPTS_WITH_THE_SHORTEST_PAUSE).coerceIn(0, 30)
  return minOf(ServiceTaskDeliveryConfiguration.SHORTEST_PAUSE.multipliedBy(1L shl doublings), longest)
}

private const val ATTEMPTS_WITH_THE_SHORTEST_PAUSE = 10
