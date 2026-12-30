/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant

/** What becomes of an open task when the job stream breaks, which makes the engine give up its lock and deliver the job again. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ServiceTaskRepeatIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `an open task outlives a restart of the engine, and its handler is not called again`() {
    ZenBpmEngineContainer().use { container ->
      container.start()
      TcpRelay.to(container.restAddress.removePrefix("http://")).use { rest ->
        TcpRelay.to(container.grpcAddress).use { grpc ->
          EngineUnderTest("http://${rest.address}", requestTimeout = Duration.ofSeconds(1)).use { restarted ->
            ApplicationUnderTest(restarted, configuration(), grpc.address).use { application ->
              val process = TestModel.bpmn("service-task")
              restarted.client.deployProcess(process.content)
              val tasks = Tasks()
              application.start().subscribe(process.id, tasks)
              restarted.client.startInstance(process.id)
              val task = tasks.await()
              val token = checkNotNull(application.openDeliveries[task.taskId.toLong()]?.token)

              rest.cut()
              grpc.cut()
              container.restart()
              rest.restoreTo(container.restAddress.removePrefix("http://"))
              // The commands find the engine again before the stream does, so the extension is refused while the job has not come again.
              Thread.sleep(LOCK.multipliedBy(2).toMillis())
              assertThat(restarted.client.job(task.taskId.toLong())?.state).isEqualTo(JobState.ACTIVE)
              assertThat(application.openDeliveries[task.taskId.toLong()]?.token).isEqualTo(token)
              grpc.restoreTo(container.grpcAddress)
              eventually { application.stream.state == JobStreamState.Connected }
              val connected = Instant.now()
              eventually { application.openDeliveries[task.taskId.toLong()]?.token != token }
              println("MEASURED the job came again ${Duration.between(connected, Instant.now()).toMillis()} ms after the stream was back")

              // Locked by the new token, or it would be delivered once more.
              Thread.sleep(LOCK.multipliedBy(3).toMillis())
              assertThat(tasks.all).hasSize(1)
              assertThat(tasks.ended).isEmpty()
              application.completion.completeTask(CompleteTaskCmd(task.taskId)).get()
              assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
              assertThat(restarted.client.job(task.taskId.toLong())?.state).isEqualTo(JobState.COMPLETED)
            }
          }
        }
      }
    }
  }

  @Test
  fun `when the stream of one application instance ends, another gets the task at once, and the first may still complete it`() = twoInstances { first, second ->
    val broken = Instant.now()
    relay.cut()
    val again = second.tasks.await()
    println("MEASURED the second instance got the task ${Duration.between(broken, again.at).toMillis()} ms after the stream of the first ended")
    assertThat(Duration.between(broken, again.at)).isLessThan(Duration.ofSeconds(5))
    assertThat(again.taskId).isEqualTo(first.tasks.all.single().taskId)

    first.application.completion.completeTask(CompleteTaskCmd(again.taskId)).get()

    assertThat(first.tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
    assertThat(engine.client.job(again.taskId.toLong())?.state).isEqualTo(JobState.COMPLETED)
    // The second learns of it when it looks after the lock.
    assertThat(second.tasks.awaitEnd().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @Test
  fun `a task that went to another instance ends for the first one, whose late completion is accepted`() = twoInstances { first, second ->
    relay.cut()
    val task = second.tasks.await().taskId
    relay.restoreTo(ZenBpmEngineContainer.shared().grpcAddress)

    assertThat(first.tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    second.application.completion.completeTask(CompleteTaskCmd(task)).get()
    first.application.completion.completeTask(CompleteTaskCmd(task)).get()

    assertThat(second.tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
    assertThat(first.tasks.ended).hasSize(1)
    assertThat(first.tasks.all).hasSize(1)
  }

  private class Instance(val application: ApplicationUnderTest, val tasks: Tasks)

  private lateinit var relay: TcpRelay

  /** Two instances of an application on the shared engine. The first one's stream runs over the relay, and it holds the only task. */
  private fun twoInstances(test: (Instance, Instance) -> Unit) {
    val process = TestModel.bpmn("service-task").also { engine.client.deployProcess(it.content) }
    TcpRelay.to(ZenBpmEngineContainer.shared().grpcAddress).use { line ->
      relay = line
      ApplicationUnderTest(engine, configuration(), line.address).use { one ->
        val first = Instance(one, Tasks())
        one.start().subscribe(process.id, first.tasks)
        engine.client.startInstance(process.id)
        first.tasks.await()
        ApplicationUnderTest(engine, configuration()).use { other ->
          val second = Instance(other, Tasks())
          other.start().subscribe(process.id, second.tasks)
          eventually { other.stream.state == JobStreamState.Connected }
          test(first, second)
        }
      }
    }
  }

  private fun configuration() = ServiceTaskDeliveryConfiguration(lockTime = LOCK, shutdownGrace = Duration.ZERO)

  private companion object {
    val LOCK: Duration = Duration.ofSeconds(2)
  }
}
