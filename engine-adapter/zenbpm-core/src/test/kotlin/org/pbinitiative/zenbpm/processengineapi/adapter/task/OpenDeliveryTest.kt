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
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.job
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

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

    assertThat(delivery.endUnlessRenewed(TaskInformation.DELETE, failure)).isNull()
    assertThat(delivery.isOpen).isTrue()
    assertThat(delivery.endUnlessRenewed(TaskInformation.DELETE, delivery.named(JobFailure()))).isNotNull()
  }

  private fun delivery() = OpenDelivery(job(1), lock, "client", repository) { _, _ -> }
}
