/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import dev.bpmcrafters.processengineapi.lifecycle.TaskSubscriptionRegistrationContext
import dev.bpmcrafters.processengineapi.springboot.lifecycle.TaskSubscriptionRegistrationEvent
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.event.EventListener
import org.springframework.context.support.GenericApplicationContext
import java.util.function.Supplier

/** When the adapter delivers tasks, on the engine. */
@ExtendWith(OutputCaptureExtension::class)
internal class DeliveryLifecycleIT {

  private val client = engineClient()

  @AfterEach
  fun close() = client.close()

  private fun waiting(name: String): TestModel = TestModel.bpmn(name).also {
    client.deployProcess(it.content)
    client.startInstance(it.id)
  }

  /** How an application subscribes. */
  enum class Way { LISTENER, PARTICIPANT, BEFORE_THE_LIFECYCLE }

  private class Subscriber(private val subscribe: (TaskSubscriptionApi) -> Unit) {
    @EventListener
    fun register(event: TaskSubscriptionRegistrationEvent) = subscribe(event.getTaskSubscriptionApi())
  }

  private fun GenericApplicationContext.afterTheBeans(act: () -> Unit) = registerBean("${System.nanoTime()}", SmartInitializingSingleton::class.java, Supplier { SmartInitializingSingleton { act() } })

  private fun GenericApplicationContext.subscribing(way: Way, subscribe: (TaskSubscriptionApi) -> Unit) = when (way) {
    Way.LISTENER -> registerBean(Subscriber::class.java, Supplier { Subscriber(subscribe) })
    Way.PARTICIPANT -> afterTheBeans {
      getBean(ProcessApplicationLifecycle::class.java).at(ProcessApplicationPhase.SUBSCRIPTION_REGISTRATION) {
        subscribe((it as TaskSubscriptionRegistrationContext).getTaskSubscriptionApi())
      }
    }
    Way.BEFORE_THE_LIFECYCLE -> afterTheBeans { subscribe(getBean(TaskSubscriptionApi::class.java)) }
  }

  @ParameterizedTest
  @EnumSource
  fun `tasks that wait already are delivered at RUNNING and not before, however the application subscribes`(way: Way, output: CapturedOutput) {
    val service = waiting("service-task")
    val user = waiting("user-task")
    val tasks = Tasks()
    var early = -1

    ApplicationOfTheTest.start("user-tasks.job-types=${user.id}") {
      subscribing(way) {
        it.subscribe(TaskType.EXTERNAL, service.id, tasks)
        it.subscribe(TaskType.USER, null, tasks)
      }
      afterTheBeans {
        getBean(ProcessApplicationLifecycle::class.java).at(ProcessApplicationPhase.RUNNING - 1) {
          // Long enough for a delivery that began too early.
          Thread.sleep(1500)
          early = tasks.all.size
        }
      }
    }.use {
      eventually { tasks.all.size == 2 }
      assertThat(early).isZero()
      assertThat(output.all.lines().first { line -> "PROCESS-ENGINE-ZENBPM-003" in line }).contains("[${service.id}]")
    }
  }

  @Test
  fun `the lifecycle stops the deliveries at STOPPING, and nothing goes on after that`() {
    val service = waiting("service-task")
    val user = waiting("user-task")
    val shared = ZenBpmEngineContainer.shared()
    val tasks = Tasks()

    starterContext(
      "engine.rest-address=${shared.restAddress}", "engine.grpc-address=${shared.grpcAddress}", "user-tasks.job-types=${user.id}", "user-tasks.schedule-delivery-fixed-rate-in-seconds=1"
    ).run {
      val subscriptions = it.getBean(TaskSubscriptionApi::class.java)
      val lifecycle = it.getBean(ProcessApplicationLifecycle::class.java)
      subscriptions.subscribe(TaskType.EXTERNAL, service.id, tasks)
      subscriptions.subscribe(TaskType.USER, null, tasks)
      assertThat(it.getBean(ZenBpmJobStream::class.java).state).isEqualTo(JobStreamState.NotOpened)

      val stream = it.getBean(ZenBpmJobStream::class.java)
      val states = mutableListOf<JobStreamState>()
      // The last moment before STOPPING, and the first one after it.
      for (phase in listOf(ProcessApplicationPhase.STOPPING - 1, ProcessApplicationPhase.STOPPING + 1)) lifecycle.at(phase) { states += stream.state }

      lifecycle.transitionTo(ProcessApplicationPhase.RUNNING, TaskSubscriptionRegistrationContext(subscriptions))
      eventually { tasks.all.size == 2 }
      lifecycle.transitionTo(ProcessApplicationPhase.STOPPED)

      assertThat(states).containsExactly(JobStreamState.Connected, JobStreamState.Closed)
      assertThatNoThreadOfTheAdapterIsLeft()
      listOf(service, user).forEach { model -> client.startInstance(model.id) }
      Thread.sleep(2500)
      assertThat(tasks.all).hasSize(2)
      assertThatNoThreadOfTheAdapterIsLeft()
    }
  }

  @Test
  fun `tasks are delivered with lazy initialisation as well`() {
    val service = waiting("service-task")
    val tasks = Tasks()

    ApplicationOfTheTest.start("spring.main.lazy-initialization=true", "user-tasks.delivery-strategy=DISABLED") {
      registerBean(Subscriber::class.java, Supplier { Subscriber { it.subscribe(TaskType.EXTERNAL, service.id, tasks) } })
    }.use { tasks.await() }
  }

  /** The deliveries run already when another participant fails, and Spring Boot does not start the application then. */
  @Test
  fun `a start that fails at RUNNING leaves nothing behind`() {
    val service = waiting("service-task")
    val tasks = Tasks()

    assertThatThrownBy {
      ApplicationOfTheTest.start {
        subscribing(Way.LISTENER) { it.subscribe(TaskType.EXTERNAL, service.id, tasks) }
        afterTheBeans {
          getBean(ProcessApplicationLifecycle::class.java).at(ProcessApplicationPhase.RUNNING) {
            tasks.await()
            error("not today")
          }
        }
      }
    }.hasStackTraceContaining("not today")

    assertThat(tasks.all).hasSize(1)
    assertThatNoThreadOfTheAdapterIsLeft()
  }

  /** Then `STOPPING` comes without `RUNNING`, or not at all. */
  @ParameterizedTest
  @EnumSource(names = ["PARTICIPANT", "BEFORE_THE_LIFECYCLE"])
  fun `a start that fails before RUNNING leaves nothing behind`(way: Way) {
    assertThatThrownBy {
      ApplicationOfTheTest.start { subscribing(way) { error("not today") } }
    }.hasStackTraceContaining("not today")

    assertThatNoThreadOfTheAdapterIsLeft()
  }
}
