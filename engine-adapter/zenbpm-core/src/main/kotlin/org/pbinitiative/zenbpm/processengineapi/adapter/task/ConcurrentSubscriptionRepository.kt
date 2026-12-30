/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Subscriptions in memory, for an application that subscribes and unsubscribes while tasks are delivered. The repository of the Process Engine
 * API keeps them in a plain list, which is not safe for that, see decision 8 in the repository's DECISIONS.md.
 */
class ConcurrentSubscriptionRepository : SubscriptionRepository {

  // Read for every task, and written when the application subscribes.
  private val subscriptions = CopyOnWriteArrayList<TaskSubscriptionHandle>()
  private val active = ConcurrentHashMap<String, TaskSubscriptionHandle>()

  /** The subscriptions of this moment, the oldest first. What comes or goes later does not change the list. */
  // Copied in one step. The `toList` of Kotlin asks for the size first and for the only element after that, which may be gone by then.
  override fun getTaskSubscriptions(): List<TaskSubscriptionHandle> = ArrayList(subscriptions)

  /** Adds a subscription, also when an equal one is there: each is ended on its own. */
  override fun createTaskSubscription(subscription: TaskSubscriptionHandle) {
    subscriptions.add(subscription)
  }

  /**
   * Removes this very subscription, once if it is there twice, or none. One that is only equal to it stays: an application that registers the same handler again and ends the first subscription
   * once more would lose the second one.
   */
  override fun deleteTaskSubscription(subscription: TaskSubscriptionHandle): Unit = synchronized(subscriptions) {
    // What is added meanwhile goes to the end, so the index stays right.
    val index = subscriptions.indexOfFirst { it === subscription }
    if (index >= 0) subscriptions.removeAt(index)
  }

  override fun activateSubscriptionForTask(taskId: String, subscription: TaskSubscriptionHandle) {
    active[taskId] = subscription
  }

  override fun getActiveSubscriptionForTask(taskId: String): TaskSubscriptionHandle? = active[taskId]

  override fun deactivateSubscriptionForTask(taskId: String): TaskSubscriptionHandle? = active.remove(taskId)

  override fun getDeliveredTaskIds(taskType: TaskType): List<String> = active.entries.filter { it.value.taskType == taskType }.map { it.key }
}
