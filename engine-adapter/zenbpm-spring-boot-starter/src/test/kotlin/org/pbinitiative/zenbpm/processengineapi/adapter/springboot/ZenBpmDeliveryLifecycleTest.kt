/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.impl.lifecycle.DefaultProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import dev.bpmcrafters.processengineapi.lifecycle.TaskSubscriptionRegistrationContext
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.task.RefreshableDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.SubscribingServiceTaskDelivery
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

/** What is started and stopped, and how often. What that means for tasks is tested on the engine. */
class ZenBpmDeliveryLifecycleTest {

  private val serviceTasks = mock<SubscribingServiceTaskDelivery>()
  private val looks = AtomicInteger()

  private fun deliveries(userTasks: RefreshableDelivery = RefreshableDelivery { looks.incrementAndGet() }) =
    ZenBpmDeliveryLifecycle(DefaultProcessApplicationLifecycle(), serviceTasks, ScheduledUserTaskDelivery(userTasks, Duration.ofHours(1)), Duration.ofSeconds(1))

  @Test
  fun `a second start and a second stop do nothing`() {
    val deliveries = deliveries()

    deliveries.start()
    deliveries.start()
    eventually { looks.get() > 0 }
    deliveries.close()
    deliveries.close()
    deliveries.start()

    verify(serviceTasks, times(1)).start()
    verify(serviceTasks, times(1)).close()
    assertThat(looks).hasValue(1)
    assertThatNoThreadOfTheAdapterIsLeft()
  }

  /** The wait for the handlers of service tasks may take the whole grace. */
  @Test
  fun `no further user task is looked for while the stop waits for service tasks`() {
    var userTasksStopped = false
    val stoppedBefore = CompletableFuture<Boolean>()
    whenever(serviceTasks.close()).then { stoppedBefore.complete(userTasksStopped) }
    val deliveries = deliveries(object : RefreshableDelivery, AutoCloseable {
      override fun refresh() = Unit
      override fun close() {
        userTasksStopped = true
      }
    })
    deliveries.start()

    deliveries.close()

    assertThat(stoppedBefore).isCompletedWithValue(true)
  }

  @Test
  fun `a stop can come without a start, and a start after it delivers nothing`() {
    val deliveries = deliveries()

    deliveries.close()
    deliveries.start()

    verify(serviceTasks).close()
    verify(serviceTasks, never()).start()
    assertThatNoThreadOfTheAdapterIsLeft()
  }

  @Test
  fun `the delivery of service tasks ends also when the application's own one of user tasks cannot`() {
    val deliveries = deliveries(object : RefreshableDelivery, AutoCloseable {
      override fun refresh() = Unit
      override fun close() = error("no")
    })
    deliveries.start()

    assertThatThrownBy { deliveries.close() }.hasMessage("no")

    verify(serviceTasks).close()
    assertThatNoThreadOfTheAdapterIsLeft()
  }

  /** With `CUSTOM` a bean of such a type is the application's own business, and it is told when to look by the application. */
  @ParameterizedTest
  @CsvSource("SCHEDULED, 1", "CUSTOM, 0")
  fun `a delivery of user tasks of the application's own is told to look with the strategy SCHEDULED only`(strategy: String, expected: Int) {
    LocalEngine().use { engine ->
      starterContext("engine.rest-address=${engine.address}", "service-tasks.delivery-strategy=CUSTOM", "user-tasks.delivery-strategy=$strategy")
        .withBean(RefreshableDelivery::class.java, { RefreshableDelivery { looks.incrementAndGet() } })
        .run {
          it.getBean(ProcessApplicationLifecycle::class.java)
            .transitionTo(ProcessApplicationPhase.RUNNING, TaskSubscriptionRegistrationContext(it.getBean(TaskSubscriptionApi::class.java)))
          Thread.sleep(500)
          assertThat(looks).hasValue(expected)
          // Nothing would end this thread, if there were one for an application the adapter does nothing for.
          assertThat("zenbpm-keep-alive" in threadsOfTheAdapter()).isEqualTo(expected == 1)
        }
    }
  }
}
