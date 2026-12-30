/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskSubscription
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.task.UnsubscribeFromTaskCmd
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands

/** One application instance with the delivery of user tasks. The test says when it looks. */
internal class UserTaskApplication(commands: EngineCommands, vararg jobTypes: String) : AutoCloseable {

  val repository = ConcurrentSubscriptionRepository()
  val openTasks = OpenUserTasks(repository)
  val delivery = PullUserTaskDelivery(commands.calls, repository, openTasks, setOf(*jobTypes))
  val subscriptions: TaskSubscriptionApi = ZenBpmTaskSubscriptionApiImpl(repository, userTaskJobTypes = setOf(*jobTypes))

  fun subscribe(tasks: Tasks, element: String? = null, restrictions: Map<String, String> = emptyMap(), payload: Set<String>? = null): TaskSubscription =
    subscriptions.subscribeForTask(userTasks(tasks, restrictions, element, payload)).get()

  fun unsubscribe(subscription: TaskSubscription) {
    subscriptions.unsubscribe(UnsubscribeFromTaskCmd(subscription)).get()
  }

  fun look(times: Int = 1) = repeat(times) { delivery.refresh() }

  override fun close() = delivery.close()
}

/** What a handler was told, as the reasons in their order. */
internal val Tasks.reasons get() = all.map { it.information.reason }

internal val HandledTask.assignee get() = information.meta["assignee"]

internal fun userTasks(tasks: Tasks, restrictions: Map<String, String> = emptyMap(), element: String? = null, payload: Set<String>? = null) =
  SubscribeForTaskCmd(restrictions, TaskType.USER, element, payload, tasks, tasks.terminations)
