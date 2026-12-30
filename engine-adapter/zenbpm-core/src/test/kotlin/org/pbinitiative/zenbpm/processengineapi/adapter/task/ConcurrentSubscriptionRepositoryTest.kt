/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskHandler
import dev.bpmcrafters.processengineapi.task.TaskTerminationHandler
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class ConcurrentSubscriptionRepositoryTest {

  private val repository = ConcurrentSubscriptionRepository()

  /** With the plain list of the Process Engine API this ends in a `ConcurrentModificationException` or loses subscriptions. */
  @Test
  fun `subscriptions come and go on several threads while others read them`() {
    val threads = 8
    val each = 500
    val begin = CountDownLatch(1)
    val writing = AtomicBoolean(true)
    // No virtual threads: the readers never pause, and on a machine with four cores they would leave none to the writers.
    val executor = Executors.newCachedThreadPool()
    try {
      val readers = (1..4).map {
        executor.submit(Callable {
          begin.await()
          while (writing.get()) repository.getTaskSubscriptions().forEach { check(it.taskDescriptionKey != null) }
        })
      }
      val writers = (1..threads).map { thread ->
        executor.submit(Callable {
          begin.await()
          repeat(each) { number ->
            val stays = subscription("$thread-$number")
            val goes = subscription("$thread-$number-goes")
            repository.createTaskSubscription(stays)
            repository.createTaskSubscription(goes)
            repository.deleteTaskSubscription(goes)
          }
        })
      }

      begin.countDown()

      writers.forEach { it.get(1, TimeUnit.MINUTES) }
      writing.set(false)
      readers.forEach { it.get(1, TimeUnit.MINUTES) }
    } finally {
      writing.set(false)
      executor.shutdownNow()
    }
    val expected = (1..threads).flatMap { thread -> (0..<each).map { "$thread-$it" } }
    assertThat(repository.getTaskSubscriptions().map { it.taskDescriptionKey }).containsExactlyInAnyOrderElementsOf(expected)
  }

  /** The copy of a list that has one element has to be one step as well. */
  @Test
  fun `the only subscription comes and goes while others read it`() {
    val only = subscription("only")
    val writing = AtomicBoolean(true)
    Executors.newFixedThreadPool(2).use { threads ->
      val reader = threads.submit(Callable {
        while (writing.get()) check(repository.getTaskSubscriptions() in listOf(emptyList(), listOf(only)))
      })

      repeat(200_000) {
        repository.createTaskSubscription(only)
        repository.deleteTaskSubscription(only)
      }
      writing.set(false)

      reader.get(1, TimeUnit.MINUTES)
    }
  }

  @Test
  fun `the same subscription made twice is ended twice`() {
    val subscription = subscription("type")
    repeat(2) { repository.createTaskSubscription(subscription) }

    repository.deleteTaskSubscription(subscription)

    assertThat(repository.getTaskSubscriptions()).containsExactly(subscription)
    repository.deleteTaskSubscription(subscription)
    assertThat(repository.getTaskSubscriptions()).isEmpty()
  }

  @Test
  fun `of two equal subscriptions the one that is ended goes`() {
    val (first, second) = subscription("type").let { it to it.copy() }
    listOf(first, second).forEach(repository::createTaskSubscription)

    // An application may end one more than once, and means that one.
    repeat(2) { repository.deleteTaskSubscription(second) }

    assertThat(repository.getTaskSubscriptions().single()).isSameAs(first)
    repository.deleteTaskSubscription(first)
    assertThat(repository.getTaskSubscriptions()).isEmpty()
  }

  @Test
  fun `the subscription of a task is known until it is deactivated`() {
    val service = subscription("type")
    val user = subscription("form", TaskType.USER)

    repository.activateSubscriptionForTask("1", service)
    repository.activateSubscriptionForTask("2", user)

    assertThat(repository.getActiveSubscriptionForTask("1")).isSameAs(service)
    assertThat(repository.getDeliveredTaskIds(TaskType.EXTERNAL)).containsExactly("1")
    assertThat(repository.getDeliveredTaskIds(TaskType.USER)).containsExactly("2")
    assertThat(repository.deactivateSubscriptionForTask("1")).isSameAs(service)
    assertThat(repository.deactivateSubscriptionForTask("1")).isNull()
    assertThat(repository.getActiveSubscriptionForTask("1")).isNull()
  }

  private fun subscription(key: String, type: TaskType = TaskType.EXTERNAL) =
    TaskSubscriptionHandle(type, null, emptyMap(), key, TaskHandler { _, _ -> }, TaskTerminationHandler { })
}
