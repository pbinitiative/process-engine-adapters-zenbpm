/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.TaskHandler
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.springframework.context.ConfigurableApplicationContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** What becomes of the tasks whose handlers run when the application stops, on the engine. A second application is there to get a task that is given up. */
internal class DeliveryStopIT {

  private val client = engineClient()
  private val opened = CopyOnWriteArrayList<AutoCloseable>(listOf(client))

  @AfterEach
  fun close() = opened.reversed().forEach { it.close() }

  private fun waiting(name: String): Pair<TestModel, Long> = TestModel.bpmn(name).let {
    client.deployProcess(it.content)
    it to client.startInstance(it.id).key
  }

  private fun application(vararg properties: String) = ApplicationOfTheTest.start(*properties).also(opened::add)

  private fun ConfigurableApplicationContext.subscribe(type: TaskType, description: String?, handler: TaskHandler) =
    getBean(TaskSubscriptionApi::class.java).subscribe(type, description, handler)

  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `a handler that runs when the stop begins ends its task, whether it waits for its command or not, and nobody gets the task again`(waits: Boolean) {
    val engine = ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")
    val (process, _) = waiting("service-task")
    val stopping = CountDownLatch(1)
    TcpRelay.to(engine).use { relay ->
      val stopped = application("engine.rest-address=http://${relay.address}", "user-tasks.delivery-strategy=DISABLED")
      val completion = stopped.getBean(ServiceTaskCompletionApi::class.java)
      val tasks = Tasks {
        stopping.await()
        // The command takes its time, and the lock has to stay for as long.
        relay.cut()
        val command = completion.completeTask(CompleteTaskCmd(it.taskId))
        if (waits) command.get()
      }
      stopped.subscribe(TaskType.EXTERNAL, process.id, tasks)
      stopped.getBean(ProcessApplicationLifecycle::class.java).at(ProcessApplicationPhase.STOPPING - 1) { stopping.countDown() }
      val task = tasks.await()
      val next = Tasks()
      application("user-tasks.delivery-strategy=DISABLED").subscribe(TaskType.EXTERNAL, process.id, next)

      val closing = thread { stopped.close() }
      Thread.sleep(2000)
      relay.restoreTo(engine)
      closing.join()

      assertThat(client.job(task.taskId.toLong())?.state).isEqualTo(JobState.COMPLETED)
      Thread.sleep(1000)
      assertThat(next.all).isEmpty()
      assertThat(tasks.all).hasSize(1)
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `a handler that outlives the stop leaves no incident, and the next application gets the task with the same retries`(throws: Boolean) {
    val (process, instance) = waiting("service-task")
    val release = CountDownLatch(1)
    val outcome = CompletableFuture<Throwable?>()
    val stopped = application("user-tasks.delivery-strategy=DISABLED", "service-tasks.shutdown-grace=1s")
    val completion = stopped.getBean(ServiceTaskCompletionApi::class.java)
    val tasks = Tasks {
      release.await()
      if (throws) {
        outcome.complete(null)
        error("interrupted by the stop")
      }
      outcome.complete(runCatching { completion.completeTask(CompleteTaskCmd(it.taskId)).get() }.exceptionOrNull())
    }
    stopped.subscribe(TaskType.EXTERNAL, process.id, tasks)
    val before = tasks.await()

    stopped.close()
    release.countDown()

    // The executor and the client are gone, and the handler is told so.
    assertThat(outcome.get() == null).isEqualTo(throws)
    val next = Tasks()
    application("user-tasks.delivery-strategy=DISABLED").subscribe(TaskType.EXTERNAL, process.id, next)
    val again = next.await()
    assertThat(again.taskId).isEqualTo(before.taskId)
    assertThat(again.meta["retries"]).isEqualTo(before.meta["retries"]).isNotNull()
    assertThat(client.incidents(instance).items).isEmpty()
  }

  /** Whatever stops the application may kill it after a while, and the waits must not add up. */
  @Test
  fun `the stop waits for handlers of both kinds within one grace`() {
    val (service, _) = waiting("service-task")
    val (user, _) = waiting("user-task")
    val release = CountDownLatch(1)
    val application = application("user-tasks.job-types=${user.id}", "service-tasks.shutdown-grace=4s")
    val tasks = Tasks { release.await() }
    try {
      application.subscribe(TaskType.EXTERNAL, service.id, tasks)
      application.subscribe(TaskType.USER, null, tasks)
      eventually { tasks.all.size == 2 }
      val begun = Instant.now()

      application.close()

      assertThat(Duration.between(begun, Instant.now())).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(7))
    } finally {
      release.countDown()
    }
  }

  @Test
  fun `the stop waits for the handler of a user task that runs`() {
    val (user, _) = waiting("user-task")
    val done = CountDownLatch(1)
    val application = application("user-tasks.job-types=${user.id}")
    val tasks = Tasks {
      Thread.sleep(1500)
      done.countDown()
    }
    application.subscribe(TaskType.USER, null, tasks)
    tasks.await()

    application.close()

    assertThat(done.count).isZero()
    assertThat(threadsOfTheAdapter()).isEmpty()
  }
}
