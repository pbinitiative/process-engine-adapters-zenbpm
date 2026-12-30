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
import dev.bpmcrafters.processengineapi.task.TaskType
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.everyPage
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.util.concurrent.atomic.AtomicBoolean

private val logger = KotlinLogging.logger {}

/**
 * Delivers user tasks to the handlers of the application. The engine tells nobody of a user task, so each [refresh] lists the active ones and compares them with what
 * was delivered before, see decision 17 in the repository's DECISIONS.md.
 *
 * The handlers run one after another on the thread of [refresh]. What fails, a handler or a read, is tried again at a later look, and nothing is repeated within one.
 *
 * @param subscriptionRepository has to be safe for concurrent use, as [ConcurrentSubscriptionRepository] is, and to hand out the very objects it was given: two
 *   subscriptions that are equal are told apart
 * @param openTasks shared with the completion and the modification of user tasks
 * @param jobTypes the job types that are user tasks, see decision 18 in the repository's DECISIONS.md. A job of another element in one of them is left alone.
 * @param enricher may be shared with other deliveries, which then share what it remembers
 */
class PullUserTaskDelivery @JvmOverloads constructor(
  private val calls: EngineCalls,
  private val subscriptionRepository: SubscriptionRepository,
  private val openTasks: OpenUserTasks,
  private val jobTypes: Set<String> = setOf(ZenBpmTaskSubscriptionApiImpl.DEFAULT_USER_TASK_JOB_TYPE),
  private val enricher: JobEnricher = JobEnricher(calls),
) : RefreshableDelivery, AutoCloseable {

  init {
    require(jobTypes.isNotEmpty() && jobTypes.none { it.isBlank() }) { "User tasks are looked for by job type, and the configured types are ${jobTypes.map { "'$it'" }}." }
  }

  private val looking = AtomicBoolean()

  @Volatile
  private var stopped = false

  // Written by the look only.
  private var outage = false

  /**
   * One look at the user tasks. While another one runs, this does nothing, also when a handler calls it. It throws nothing that comes from the engine or a handler.
   */
  override fun refresh() {
    if (!looking.compareAndSet(false, true)) {
      logger.debug { "PROCESS-ENGINE-ZENBPM-135: The last look at the user tasks still runs, so this one is left out." }
      return
    }
    try {
      if (!stopped) look()
    } finally {
      // What the look added after the tasks were forgotten.
      if (stopped) openTasks.forget()
      looking.set(false)
    }
  }

  /**
   * Ends the delivery for good. A look that runs calls no further handler, and this does not wait for the one that runs. Nobody is told what becomes of the open
   * tasks, and the next delivery gets each as a new one. It must not begin before [refresh] has returned.
   */
  override fun close() {
    stopped = true
    openTasks.forget()
  }

  private fun look() {
    if (openTasks.isEmpty && subscriptions().isEmpty()) return
    val look = openTasks.beginLook()
    try {
      val listing = list()
      for (job in listing.jobs) {
        if (stopped) return
        offer(job, look)
      }
      if (listing.complete) answered()
    } catch (e: ZenBpmException.Unavailable) {
      unanswered(e)
    }
  }

  /** The active user tasks. All pages come before the first handler: the engine counts pages by position, and a handler that ends its task would shift the next one. */
  private class Listing(val jobs: List<JobRef>, val complete: Boolean)

  private fun list(): Listing {
    val jobs = mutableListOf<JobRef>()
    var complete = true
    for (type in jobTypes) {
      try {
        everyPage { page -> calls.once { jobs(JobFilter(type, state = JobState.ACTIVE), page) } }.takeWhile { !stopped }.filterTo(jobs) { it.isUserTask }
      } catch (e: RuntimeException) {
        // The tasks of the pages that were read are tasks all the same.
        complete = false
        unanswered(e)
        if (e is ZenBpmException.Unavailable) break
      }
    }
    return Listing(jobs, complete)
  }

  private fun offer(job: JobRef, look: Long) {
    val known = openTasks[job.key]
    val before = known?.subscription
    val subscribed = before?.takeIf(::isSubscribed)
    // A pause is one of the handler that failed, and of no other.
    if (known?.isPaused(look) == true && before === subscribed) return
    try {
      val subscription = subscribed ?: subscriptionFor(job) ?: return
      val task = known ?: openTasks.found(job.key)
      val reason = task.due(subscription, job.assignedTo) ?: return
      deliver(job, task, subscription, reason, look)
    } catch (e: ZenBpmException.Unavailable) {
      // This look ends here. The next one passes the task over, so that a read that always fails keeps no other task away.
      openTasks.found(job.key).failed(look)
      throw e
    } catch (e: InstanceGone) {
      logger.debug { "PROCESS-ENGINE-ZENBPM-136: The user task ${job.key} is not delivered now: ${e.message}" }
    } catch (e: RuntimeException) {
      val pause = openTasks.found(job.key).failed(look)
      logger.warn { "PROCESS-ENGINE-ZENBPM-137: The user task ${job.key} cannot be delivered, because its process instance cannot be read. Looks until the next attempt: $pause. ${e.message ?: e}" }
    }
  }

  private fun deliver(job: JobRef, task: OpenUserTask, subscription: TaskSubscriptionHandle, reason: String, look: Long) {
    val row = read(job.processInstanceKey)
    if (row.state == ProcessInstanceState.COMPLETED || row.state == ProcessInstanceState.TERMINATED) throw InstanceGone("Its process instance has ended.")
    val information = job.toTaskInformation(enricher.owningInstance(row.key) { if (it == row.key) row else read(it) })
    val payload = payload(job, row).filterBySubscription(subscription)
    // The reads may have taken a while. A stop that comes later than this finds the task and forgets it.
    if (!isSubscribed(subscription) || !task.begin(DeliveredTask(subscription, information)) || stopped) return
    logger.debug { "PROCESS-ENGINE-ZENBPM-138: Delivering the user task ${job.key} with the reason '$reason'." }
    try {
      subscription.action.accept(information.withReason(reason), payload)
      task.handlerReturned()
    } catch (e: Throwable) {
      if (stopped) return logger.warn(e) { "PROCESS-ENGINE-ZENBPM-142: The handler of the user task ${job.key} failed after the delivery was stopped. The next delivery gets the task." }
      val pause = task.failed(look)
      logger.error(e) { "PROCESS-ENGINE-ZENBPM-139: The handler of the user task ${job.key} at '${job.elementId}' failed. Looks until it gets the task again: $pause." }
    }
  }

  /**
   * The variables of the row the task is in, and those of the job the row does not have, which are its mapped inputs, see decision 20 in the repository's DECISIONS.md. The
   * job of a multi-instance element has the item of its iteration, and the row what all of them share, so there the job counts.
   */
  private fun payload(job: JobRef, row: ProcessInstanceRef): Map<String, Any?> =
    if (row.processType == ProcessType.MULTI_INSTANCE) row.variables + job.inputVariables else job.inputVariables + row.variables

  /** The oldest subscription that accepts the task. The process instance is read only for one that names it, and only when all else fits. */
  private fun subscriptionFor(job: JobRef): TaskSubscriptionHandle? {
    val ofTheJob = job.toTaskInformation(null).meta
    val complete by lazy(LazyThreadSafetyMode.NONE) { job.toTaskInformation(enricher.owningInstance(job.processInstanceKey, ::read)) }
    return subscriptions()
      .filter { it.taskDescriptionKey == null || it.taskDescriptionKey == job.elementId }
      .filter { it.selection.all { (key, value) -> key !in TOLD_BY_THE_JOB || ofTheJob[key] == value } }
      .firstOrNull { TOLD_BY_THE_JOB.containsAll(it.selection.keys) || it.accepts(complete) }
  }

  private fun subscriptions() = subscriptionRepository.getTaskSubscriptions().filter { it.taskType == TaskType.USER }

  private fun isSubscribed(subscription: TaskSubscriptionHandle) = subscriptionRepository.getTaskSubscriptions().any { it === subscription }

  private class InstanceGone(message: String) : RuntimeException(message)

  /** A node that lags behind may not have the row yet, and the next look asks again. */
  private fun read(processInstanceKey: Long): ProcessInstanceRef =
    calls.once { instance(processInstanceKey) } ?: throw InstanceGone("The engine has no process instance $processInstanceKey.")

  private fun unanswered(e: RuntimeException) {
    if (outage) return logger.debug { "PROCESS-ENGINE-ZENBPM-143: The user tasks still cannot be looked for: ${e.message ?: e}" }
    outage = true
    logger.warn { "PROCESS-ENGINE-ZENBPM-140: The user tasks cannot be looked for, or not all of them. Each look asks again, and this is said once until one succeeds: ${e.message ?: e}" }
  }

  private fun answered() {
    if (outage) logger.info { "PROCESS-ENGINE-ZENBPM-141: The engine answers the looks at the user tasks again." }
    outage = false
  }

  private companion object {
    /** The restrictions that are compared without the process instance. */
    val TOLD_BY_THE_JOB = setOf(CommonRestrictions.ACTIVITY_ID, CommonRestrictions.ACTIVITY_INSTANCE_ID, CommonRestrictions.EXECUTION_ID)
  }
}
