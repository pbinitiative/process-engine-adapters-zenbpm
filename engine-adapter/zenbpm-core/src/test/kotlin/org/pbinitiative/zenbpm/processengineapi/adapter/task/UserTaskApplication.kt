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
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.UserTaskModificationApi
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** One application instance with the delivery of user tasks. The test says when it looks. */
internal class UserTaskApplication(commands: EngineCommands, vararg jobTypes: String) : AutoCloseable {

  val repository = ConcurrentSubscriptionRepository()

  /** How far the clock of this application instance is ahead, for what it does only a while later. */
  @Volatile
  var ahead: Duration = Duration.ZERO

  /** When the clock of this application instance stands still, but for [ahead]. */
  @Volatile
  private var stoppedAt: Instant? = null

  /** From now on only [ahead] moves the clock, so that a slow machine changes nothing. */
  fun stopClock() {
    stoppedAt = Instant.now()
  }

  val openTasks = OpenUserTasks(repository, object : Clock() {
    override fun instant(): Instant = (stoppedAt ?: Instant.now()) + ahead
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId) = throw UnsupportedOperationException()
  })
  val completion: UserTaskCompletionApi = ZenBpmUserTaskCompletionApiImpl(commands, openTasks)
  val modification: UserTaskModificationApi = ZenBpmUserTaskModificationApiImpl(commands, openTasks)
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
