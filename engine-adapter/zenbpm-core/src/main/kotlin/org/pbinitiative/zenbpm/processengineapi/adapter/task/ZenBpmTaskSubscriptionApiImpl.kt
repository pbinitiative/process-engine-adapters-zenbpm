/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.impl.task.AbstractTaskSubscriptionApiImpl
import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskExecutionObserver
import dev.bpmcrafters.processengineapi.task.TaskSubscription
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.task.UnsubscribeFromTaskCmd
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import java.util.concurrent.CompletableFuture

/**
 * Registers what the application subscribes to, and tells the deliveries, see decision 8 in the repository's DECISIONS.md. A restriction to a
 * tenant is accepted and has no effect, see decision 27 in the repository's DECISIONS.md.
 *
 * @param subscriptionRepository has to be safe for concurrent use, as [ConcurrentSubscriptionRepository] is
 * @param listeners the deliveries that serve the subscriptions
 * @param userTaskJobTypes the job types that are user tasks. No subscription for a service task may name one.
 * @param observers watch every delivery and termination, in this order
 */
class ZenBpmTaskSubscriptionApiImpl @JvmOverloads constructor(
  subscriptionRepository: SubscriptionRepository,
  private val listeners: List<TaskSubscriptionListener> = emptyList(),
  private val userTaskJobTypes: Set<String> = setOf(DEFAULT_USER_TASK_JOB_TYPE),
  observers: List<TaskExecutionObserver> = emptyList(),
) : AbstractTaskSubscriptionApiImpl(subscriptionRepository, observers) {

  /**
   * Subscribes to the service tasks of one job type, which [SubscribeForTaskCmd.taskDescriptionKey] names. The id of an element does not serve
   * in its place; use the restriction `activityId` to select an element.
   *
   * @throws IllegalArgumentException for a subscription that could never receive a task, or has a restriction that is not supported
   * @throws UnsupportedOperationException for user tasks, which are not delivered yet
   */
  override fun subscribeForTask(cmd: SubscribeForTaskCmd): CompletableFuture<TaskSubscription> {
    if (cmd.taskType == TaskType.USER) {
      throw UnsupportedOperationException("User tasks are not delivered yet, so nobody can subscribe to them.")
    }
    requireServedJobType(cmd.taskDescriptionKey)
    workerLockDuration(cmd.restrictions)
    // Copies, because the subscription keeps both for as long as it lives, and the maps are the caller's.
    val command = cmd.copy(restrictions = cmd.restrictions.toMap(), payloadDescription = cmd.payloadDescription?.toSet())
    return super.subscribeForTask(command).also { changed(it.join()) }
  }

  /** Ends the subscription. A task that waits for its handler is not given to it any more; one that was delivered stays open. */
  override fun unsubscribe(cmd: UnsubscribeFromTaskCmd): CompletableFuture<Empty> = super.unsubscribe(cmd).also { changed(cmd.subscription) }

  override fun getSupportedRestrictions(): Set<String> = SUPPORTED_RESTRICTIONS

  override fun meta(instance: MetaInfoAware): MetaInfo = EmptyMetaInfo

  private fun requireServedJobType(jobType: String?) {
    require(!jobType.isNullOrBlank()) {
      "A subscription for service tasks needs the job type as its taskDescriptionKey: ZenBPM delivers by job type, and knows no subscription to all of them."
    }
    require(jobType !in userTaskJobTypes) {
      "The job type '$jobType' is one of user tasks, so no service task is delivered for it. The user-task job types are ${userTaskJobTypes.joinToString { "'$it'" }}."
    }
  }

  private fun changed(subscription: TaskSubscription) = listeners.forEach { it.subscriptionsChanged(subscription as TaskSubscriptionHandle) }

  companion object {
    /** The job type the engine gives a user task whose model names none. */
    const val DEFAULT_USER_TASK_JOB_TYPE = "user-task-type"
  }
}
