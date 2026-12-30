/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.job
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture

internal class OpenDeliveryTest {

  private val repository = ConcurrentSubscriptionRepository()
  private val task = DeliveredTask(TaskSubscriptionHandle(TaskType.EXTERNAL, null, emptyMap(), "charge", { _, _ -> }, { }), TaskInformation("1", emptyMap()))
  private val lock = JobLock(Instant.now(), Duration.ofMinutes(5))

  @Test
  fun `of all that end a delivery at the same moment one does`() {
    Executors.newFixedThreadPool(8).use { threads ->
      repeat(500) {
        val delivery = delivery().apply { begin(task) }
        val start = CountDownLatch(1)

        val endings = (1..8).map { number ->
          threads.submit(Callable {
            start.await()
            delivery.end("$number")
          })
        }
        start.countDown()

        assertThat(endings.mapNotNull { it.get() }).hasSize(1)
        assertThat(repository.getActiveSubscriptionForTask("1")).isNull()
      }
    }
  }

  @Test
  fun `a delivery that ended does not reach the handler, and is not renewed`() {
    val delivery = delivery()

    val ending = delivery.end(TaskInformation.DELETE)

    assertThat(ending?.task).isNull()
    assertThat(delivery.begin(task)).isFalse()
    assertThat(delivery.adopt(job(1), lock)).isFalse()
    assertThat(repository.getActiveSubscriptionForTask("1")).isNull()
  }

  @Test
  fun `a failure that was refused for its token does not end a delivery that has another one now`() {
    val delivery = delivery()
    val failure = delivery.named(JobFailure())
    delivery.adopt(job(1, token = 2), lock)

    assertThat(delivery.endUnlessRenewed(TaskInformation.DELETE, failure, lockRemains = false)).isNull()
    assertThat(delivery.isOpen).isTrue()
    assertThat(delivery.endUnlessRenewed(TaskInformation.DELETE, delivery.named(JobFailure()), lockRemains = false)).isNotNull()
  }

  /** The engine may hand the next attempt out before it has answered the failure that led to it. */
  @Test
  fun `a delivery that a successor ends was ended by the application only while a failure of it is under way`() {
    assertThat(delivery().endBySuccessor()?.reason).isEqualTo(TaskInformation.DELETE)
    assertThat(delivery().apply { commandBegins() }.endBySuccessor()?.reason).isEqualTo(TaskInformation.DELETE)
    assertThat(delivery().apply { commandBegins(failsTheTask = true) }.endBySuccessor()?.reason).isEqualTo(TaskInformation.COMPLETE)
    val refused = delivery().apply {
      commandBegins(failsTheTask = true)
      commandEnded()
    }
    assertThat(refused.endBySuccessor()?.reason).isEqualTo(TaskInformation.DELETE)
  }

  @Test
  fun `a late answer to the extension of an older delivery does not count for the current one`() {
    val delivery = delivery()
    delivery.adopt(job(1, token = 2), lock)

    delivery.lockExtended(1, lock.end.plusSeconds(60))
    assertThat(delivery.lockEnd).isEqualTo(lock.end)
    delivery.lockExtended(2, lock.end.plusSeconds(60))
    assertThat(delivery.lockEnd).isEqualTo(lock.end.plusSeconds(60))
  }

  /** A plan holds the delivery with its variables, and half a lock can be long. */
  @Test
  fun `nothing is planned for a delivery that has ended`() {
    val (first, second, late) = List(3) { mock<ScheduledFuture<*>>() }
    val delivery = delivery()
    delivery.nextRound(first)
    verify(first, never()).cancel(any())

    delivery.nextRound(second)
    verify(first).cancel(false)
    verify(second, never()).cancel(any())
    delivery.end(TaskInformation.DELETE)
    verify(second).cancel(false)
    delivery.nextRound(late)
    verify(late).cancel(false)
  }

  private fun delivery() = OpenDelivery(job(1), lock, "client", repository, HeldSlots(DeliveryTimer()) { }) { _, _ -> }
}
