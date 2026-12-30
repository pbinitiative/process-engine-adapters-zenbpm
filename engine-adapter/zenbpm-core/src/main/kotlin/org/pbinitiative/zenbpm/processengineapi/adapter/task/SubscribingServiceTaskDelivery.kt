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
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
 * @param enricher may be shared with other deliveries, which then share what it remembers
 */
class SubscribingServiceTaskDelivery @JvmOverloads constructor(
  private val stream: ZenBpmJobStream,
  private val calls: EngineCalls,
  private val clientId: String,
  private val subscriptionRepository: SubscriptionRepository,
  private val openDeliveries: OpenDeliveries,
  private val configuration: ServiceTaskDeliveryConfiguration = ServiceTaskDeliveryConfiguration(),
  private val enricher: JobEnricher = JobEnricher(calls),
) : TaskSubscriptionListener, AutoCloseable {

  private val timer = DeliveryTimer()
  private val subscriptions = JobTypeSubscriptions(stream, subscriptionRepository, configuration, timer)
  private val lockKeeper = JobLockKeeper(calls, openDeliveries, clientId, configuration.maxLockTime, timer) { stream.state == JobStreamState.Connected }

  // A queue without a limit: how many jobs can wait in it is limited by what the stream asks the engine for.
  private val handlers = configuration.handlerThreads.let { threads ->
    ThreadPoolExecutor(threads, threads, 1, TimeUnit.MINUTES, LinkedBlockingQueue(), handlerThreads(), ThreadPoolExecutor.DiscardPolicy())
      .apply { allowCoreThreadTimeOut(true) }
  }

  // The job types a warning was written for.
  private val unmatchedTypes = ConcurrentHashMap.newKeySet<String>()
  private val userTaskTypes = ConcurrentHashMap.newKeySet<String>()
  private val shortLockReported = AtomicBoolean()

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
   * Ends the delivery for good, see decision 30 in the repository's DECISIONS.md: unsubscribes every job type, waits for the handlers that
   * run and then for the commands under way, while the locks are still kept, and closes the stream last. Both together may take
   * [ServiceTaskDeliveryConfiguration.shutdownGrace].
   *
   * A job that still waits for a thread is not started, and a handler that throws from now on does not fail its task. The engine delivers
   * whatever is open to another application instance.
   */
  override fun close() {
    if (stopping) return
    stopping = true
    subscriptions.close()
    handlers.shutdown()
    val begun = System.nanoTime()
    val running = if (handlers.finishWithin(configuration.shutdownGrace)) 0 else handlers.activeCount
    if (running > 0) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-105: $running handlers of service tasks still run ${configuration.shutdownGrace} after the delivery was stopped. " +
          "Their tasks are delivered again, to another application instance or after the next start."
      }
    }
    // A handler may have returned without waiting for its command. If the lock went first, somebody else would get the task that it completes.
    val unanswered = openDeliveries.calls.awaitNone(configuration.shutdownGrace - Duration.ofNanos(System.nanoTime() - begun))
    if (unanswered > 0) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-152: $unanswered commands for service tasks are not answered ${configuration.shutdownGrace} after the delivery was stopped. " +
          "Their tasks may be delivered again, although the engine may still carry the commands out."
      }
    }
    // Before the stream, whose end makes the engine give up every lock.
    timer.stop()
    stream.close()
    openDeliveries.forget()
  }

  // On the thread of the stream, which must not wait.
  private fun receive(job: WaitingJobRef) {
    if (stopping) return
    val lock = subscriptions.lockOf(job)
    reportShortLock(job, lock)
    val received = openDeliveries.receive(job, lock) { before ->
      OpenDelivery(job, lock, clientId, subscriptionRepository, subscriptions.heldSlots, before?.over ?: nothingBefore(), ::failBecause)
    }
    val delivery = received.delivery
    lockKeeper.keep(delivery)
    // It arrived while the delivery was stopped, and may have missed that the open ones were forgotten.
    if (stopping && !received.adopted) delivery.forget()
    if (!received.adopted) delivery.previous.thenRun { handlers.execute { handle(job, delivery) } }
  }

  /** The engine lowers a lock above its maximum without saying so. Its clock may also be another one, and then nothing is wrong. */
  private fun reportShortLock(job: WaitingJobRef, lock: JobLock) {
    val expected = Duration.between(job.receivedAt, lock.end)
    if (job.lockUntil < job.receivedAt + expected.dividedBy(2) && shortLockReported.compareAndSet(false, true)) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-130: The engine locked the job ${job.key} of type '${job.type}' until ${job.lockUntil}, much shorter than the $expected it was asked for. Either its " +
          "clock is behind that of this machine, which does no harm, or it allows no longer lock, and tasks are delivered twice. This is said once."
      }
    }
  }

  private fun handle(job: WaitingJobRef, delivery: OpenDelivery) {
    if (stopping || !delivery.isOpen) return
    // An Error is caught as well: it would leave a job behind that is kept locked and that nobody works on.
    val (task, payload) = try {
      prepare(job) ?: return unmatched(job, delivery)
    } catch (e: UnreadableVariables) {
      return unreadable(delivery, e.cause)
    } catch (e: Throwable) {
      logger.warn { "PROCESS-ENGINE-ZENBPM-115: The service task ${job.key} of type '${job.type}' cannot be delivered now, because its process instance could not be read: ${e.message ?: e}" }
      return handBack(job, delivery, "The application '$clientId' could not read the process instance of this job.")
    }
    // The reads may have taken a while.
    if (stopping || !delivery.begin(task)) return
    logger.debug { "PROCESS-ENGINE-ZENBPM-106: Delivering the service task ${delivery.taskId} of type '${delivery.type}'." }
    try {
      task.subscription.action.accept(task.information.withReason(TaskInformation.CREATE), payload)
    } catch (e: Throwable) {
      threw(delivery, e)
    } finally {
      delivery.handlerReturned()
    }
  }

  private class UnreadableVariables(override val cause: Throwable) : RuntimeException(cause)

  /**
   * What the oldest subscription that accepts the job gets, or `null` when there is none. That is asked again after every read, because somebody
   * may have unsubscribed meanwhile: no handler is called after the end of its subscription, and no failure spends a retry then.
   */
  private fun prepare(job: WaitingJobRef): Pair<DeliveredTask, Map<String, Any?>>? {
    val information = describe(job) ?: return null
    subscriptionFor(job, information) ?: return null
    val variables = try {
      job.inputVariables
    } catch (e: Throwable) {
      subscriptionFor(job, information) ?: return null
      throw UnreadableVariables(e)
    }
    val subscription = subscriptionFor(job, information) ?: return null
    return DeliveredTask(subscription, information) to variables.filterBySubscription(subscription)
  }

  /** What a handler learns of the task, or `null` when its type and element tell already that nobody here wants it. */
  private fun describe(job: WaitingJobRef): TaskInformation? {
    if (job.isUserTask) {
      if (userTaskTypes.add(job.type)) {
        logger.warn {
          "PROCESS-ENGINE-ZENBPM-107: The job type '${job.type}', which the application subscribed to for service tasks, has user tasks as well, such as '${job.elementId}'. No " +
            "handler of service tasks gets them, and each goes back to the engine again and again. Give them a job type of their own. This is said once per job type."
        }
      }
      return null
    }
    // The job of another application costs no read when its element tells already that nobody here wants it.
    val candidates = subscriptionsFor(job)
    if (candidates.isEmpty()) return null
    val elementInstanceKey = if (candidates.any { ELEMENT_INSTANCE.any(it.restrictions::containsKey) }) enricher.elementInstanceKey(job) else null
    return job.toTaskInformation(enricher.owningInstance(job.processInstanceKey), elementInstanceKey)
  }

  private fun subscriptionFor(job: WaitingJobRef, information: TaskInformation) = subscriptionsFor(job).firstOrNull { it.accepts(information) }

  private fun subscriptionsFor(job: WaitingJobRef) = subscriptionRepository.getTaskSubscriptions().filter {
    it.taskType == TaskType.EXTERNAL && it.taskDescriptionKey == job.type && it.restrictions[CommonRestrictions.ACTIVITY_ID] in setOf(null, job.elementId)
  }

  private fun unmatched(job: WaitingJobRef, delivery: OpenDelivery) {
    if (!job.isUserTask && unmatchedTypes.add(job.type)) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-109: No subscription of the application accepts the job ${job.key} of type '${job.type}', and it goes back to the engine for another worker, with " +
          "its retries unchanged. If this goes on, another application shares the job type, or a restriction is wrong. This is said once per job type."
      }
    }
    handBack(job, delivery, "No subscription of the application '$clientId' accepts this job.")
  }

  // The threads of the handlers do not wait for the engine to take a failure: it may be away.

  private fun handBack(job: WaitingJobRef, delivery: OpenDelivery, reason: String) {
    delivery.end(TaskInformation.DELETE)?.let(openDeliveries::conclude) ?: return
    if (stopping) return
    val pause = unmatchedPause(job.attempt, configuration.unmatchedMaxBackoff)
    logger.debug { "PROCESS-ENGINE-ZENBPM-108: The job ${job.key} of type '${job.type}' goes back to the engine for $pause: $reason" }
    // A model may give none, and a failure that leaves none is an incident. With one left, the first real failure is one all the same.
    val failure = delivery.named(JobFailure(reason, retries = maxOf(1, job.retries), retryBackoff = pause))
    tellEngine("hand-back") {
      try {
        calls.call(delivery::lockEnd) { failJob(delivery.key, failure) }
      } catch (e: ZenBpmException.Gone) {
        logger.debug { "PROCESS-ENGINE-ZENBPM-110: The job ${job.key} need not go back to the engine: ${e.message}" }
      } catch (e: RuntimeException) {
        delivery.lockRemained()
        logger.warn { "PROCESS-ENGINE-ZENBPM-111: The job ${job.key} of type '${job.type}' could not go back to the engine. Its lock lapses at ${delivery.lockEnd}: ${e.message}" }
      }
    }
  }

  /** Nobody could work on the job, so it has to end as an incident somebody sees, and not to come back forever. */
  private fun unreadable(delivery: OpenDelivery, cause: Throwable) {
    if (stopping || delivery.handlerThrew(cause) == Consequence.NONE) return
    logger.error(cause) {
      "PROCESS-ENGINE-ZENBPM-131: The variables of the service task ${delivery.taskId} of type '${delivery.type}' cannot be read. No handler was called, and the task fails."
    }
  }

  private fun threw(delivery: OpenDelivery, cause: Throwable) {
    if (stopping) {
      logger.warn(cause) { "PROCESS-ENGINE-ZENBPM-112: The handler of the service task ${delivery.taskId} failed after the delivery was stopped. The task is not failed, and is delivered again." }
      return
    }
    when (delivery.handlerThrew(cause)) {
      Consequence.FAILS ->
        logger.error(cause) { "PROCESS-ENGINE-ZENBPM-113: The handler of the service task ${delivery.taskId} of type '${delivery.type}' failed, and so does the task." }
      Consequence.LATER -> logger.error(cause) {
        "PROCESS-ENGINE-ZENBPM-117: The handler of the service task ${delivery.taskId} of type '${delivery.type}' failed after it sent a command for the task. The task fails " +
          "unless that command ends it."
      }
      Consequence.NONE ->
        logger.warn(cause) { "PROCESS-ENGINE-ZENBPM-116: The handler of the service task ${delivery.taskId} of type '${delivery.type}' failed after the task had ended. That changes nothing." }
    }
  }

  // Not on the thread of the handler, nor on that of the command that left it to this.
  private fun failBecause(delivery: OpenDelivery, cause: Throwable) {
    if (!stopping) tellEngine("failure") { fail(delivery, JobFailure(cause.describe(), retryBackoff = configuration.retryTimeout)) }
  }

  private fun tellEngine(name: String, call: () -> Unit) {
    openDeliveries.calls.begins()
    inBackground(name) {
      try {
        call()
      } finally {
        openDeliveries.calls.ends()
      }
    }
  }

  private tailrec fun fail(delivery: OpenDelivery, failure: JobFailure) {
    val named = delivery.named(failure)
    val ending = try {
      calls.call(delivery::lockEnd) { failJob(delivery.key, named) }
      delivery.end(TaskInformation.DELETE)
    } catch (e: RuntimeException) {
      // Without the failure the lock lapses, and the job comes again with the same attempt. Nobody works on it any more, so that has to be a new delivery.
      val ending = delivery.endUnlessRenewed(TaskInformation.DELETE, named, lockRemains = e !is ZenBpmException.Gone)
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
    val ELEMENT_INSTANCE = setOf(CommonRestrictions.ACTIVITY_INSTANCE_ID, CommonRestrictions.EXECUTION_ID)
  }
}

private fun nothingBefore() = CompletableFuture.completedFuture(Unit)

private fun Throwable.describe() = listOfNotNull(javaClass.name, message).joinToString(": ")

/**
 * How long a job that nobody accepted stays away, in whole seconds: between one and two for its first ten attempts, then twice as long each time, up to
 * [longest]. Which second in the upper half it is, is left to chance. The engine gives the jobs of a type to its clients in turns, and jobs that all
 * come back after the same time are given out in the same order, so that each could go to the same wrong application every time.
 */
internal fun unmatchedPause(attempt: Int, longest: Duration): Duration {
  val doublings = (attempt - ATTEMPTS_WITH_THE_SHORTEST_PAUSE).coerceIn(0, 30)
  val most = minOf(Duration.ofSeconds(2L shl doublings), longest).toSeconds()
  return Duration.ofSeconds(ThreadLocalRandom.current().nextLong((most + 1) / 2, most + 1))
}

private const val ATTEMPTS_WITH_THE_SHORTEST_PAUSE = 10
