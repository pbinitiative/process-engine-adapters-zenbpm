/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.time.Duration
import java.time.Instant

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ServiceTaskFailureIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  // BPMN error

  @Test
  fun `an error leaves by the event that catches it, which hands on the variables it maps`() = application {
    val (instance, tasks) = shipping()

    completion.completeTaskByError(CompleteTaskByErrorCmd(tasks.await().taskId, "mapped", null, mapOf("missing" to 2, "note" to "x"))).get()

    assertThat(elements(instance)).contains("out-of-stock").doesNotContain("shipped")
    assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(engine.client.instance(instance)?.variables).isEqualTo(mapOf("before" to true, "receipt" to null, "missing" to 2))
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  /** The opposite of a completion, whose variables are dropped then. */
  @Test
  fun `an event without an output mapping hands on every variable of the error`() = application {
    val (instance, tasks) = shipping()

    completion.completeTaskByError(CompleteTaskByErrorCmd(tasks.await().taskId, "unmapped", null, mapOf("missing" to 2, "note" to "x"))).get()

    assertThat(elements(instance)).contains("wrong-address")
    assertThat(engine.client.instance(instance)?.variables).isEqualTo(mapOf("before" to true, "receipt" to null, "missing" to 2, "note" to "x"))
  }

  /** The pattern of the bpm-crafters examples: the work is done in the payload supplier, nobody waits for the futures, and an exception decides how the task ends. */
  @Test
  fun `a handler that works in the payload supplier can end the task by what that throws`() = application {
    val (instance, tasks) = shipping(Tasks { task ->
      try {
        completion.completeTask(CompleteTaskCmd(task.taskId, PayloadSupplier { throw NoSuchElementException("nothing left") }))
      } catch (e: NoSuchElementException) {
        completion.completeTaskByError(CompleteTaskByErrorCmd(task.taskId, "mapped", e.message, mapOf("missing" to 2)))
      }
    })

    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.COMPLETE)

    assertThat(elements(instance)).contains("out-of-stock").doesNotContain("shipped")
  }

  @Test
  fun `an error whose work outlasts the delivery does not end the next one`() = application {
    val (instance, tasks) = shipping()
    val task = tasks.await().taskId

    val future = completion.completeTaskByError(CompleteTaskByErrorCmd(task, "mapped", null, PayloadSupplier {
      engine.client.failJob(task.toLong(), JobFailure("somebody else", retries = 3, clientId = clientId))
      tasks.await(2)
      mapOf("missing" to 2)
    }))

    assertThatThrownBy { future.get() }.cause().isInstanceOf(ZenBpmException.Gone::class.java).hasMessageContaining("another delivery of it is the current one")
    assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.DELETE)
    assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.ACTIVE)
    completion.completeTask(CompleteTaskCmd(task)).get()
    assertThat(elements(instance)).contains("shipped").doesNotContain("out-of-stock")
  }

  @Test
  fun `an error nothing catches is accepted and becomes an incident`() = application {
    val (instance, tasks) = shipping()
    val task = tasks.await().taskId

    completion.completeTaskByError(CompleteTaskByErrorCmd(task, "nobody-knows-it", "unheard of")).get()

    assertThat(engine.client.incidents(instance).items).hasSize(1)
    assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.FAILED)
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
    assertThatThrownBy { completion.completeTask(CompleteTaskCmd(task)).get() }.hasCauseInstanceOf(ZenBpmException.Gone::class.java)
  }

  @Test
  fun `an error that is caught and whose next step fails, fails the future and ends the task`() = application {
    val (instance, tasks) = shipping()
    val task = tasks.await().taskId

    val future = completion.completeTaskByError(CompleteTaskByErrorCmd(task, "stuck", null))

    assertThatThrownBy { future.get() }.cause().isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("The task has ended as it was asked for")
    assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.TERMINATED)
    assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.FAILED)
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @Test
  fun `the slot of an error whose next step fails is free at once`(): Unit =
    ApplicationUnderTest(engine, ServiceTaskDeliveryConfiguration(lockTime = Duration.ofSeconds(20), maxActiveJobs = 1, shutdownGrace = Duration.ZERO)).use {
      with(it.start()) {
        val (instance, tasks) = shipping()
        runCatching { completion.completeTaskByError(CompleteTaskByErrorCmd(tasks.await().taskId, "stuck", null)).get() }
        assertThat(tasks.ended).hasSize(1)
        // The cap follows a moment later.
        Thread.sleep(500)
        val begun = Instant.now()

        engine.client.startInstance(checkNotNull(engine.client.instance(instance)?.bpmnProcessId))

        val waited = Duration.between(begun, tasks.await(2).at)
        println("MEASURED error answered 500: the next task after ${waited.toMillis()} ms, with a lock of twenty seconds and a cap of one")
        assertThat(waited).isLessThan(Duration.ofSeconds(5))
      }
    }

  /** The payload is above the limit of the engine's own connections, so the error never reaches the job. */
  @Test
  fun `an error that is answered 500 for a cancelled instance did not end the task`() = application {
    val (instance, tasks) = shipping()
    val task = tasks.await().taskId

    val future = completion.completeTaskByError(CompleteTaskByErrorCmd(task, "mapped", null, PayloadSupplier {
      engine.requests.cancel(instance)
      mapOf("missing" to "x".repeat(5 * 1024 * 1024))
    }))

    assertThatThrownBy { future.get() }.cause().isInstanceOf(ZenBpmException.Permanent::class.java).message().contains("500").doesNotContain("as it was asked for")
    assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.TERMINATED)
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.DELETE)
  }

  @Test
  fun `the job of an execution listener is a task like any other, and cannot end with an error`() = application {
    val process = deployed(TestModel.bpmn("service-task").let {
      it.with("<zenbpm:taskHeaders>", "<zenbpm:executionListeners><zenbpm:executionListener eventType=\"start\" type=\"${it.id}-listener\"/></zenbpm:executionListeners><zenbpm:taskHeaders>")
    })
    val (ofListener, ofTask) = Tasks() to Tasks()
    subscribe("${process.id}-listener", ofListener)
    subscribe(process.id, ofTask)
    engine.client.startInstance(process.id)
    val task = ofListener.await().taskId

    assertThatThrownBy { completion.completeTaskByError(CompleteTaskByErrorCmd(task, "code", null)).get() }.hasCauseInstanceOf(ZenBpmException.Permanent::class.java)
    assertThat(ofListener.ended).isEmpty()
    completion.completeTask(CompleteTaskCmd(task)).get()

    assertThat(ofTask.await().information.meta["activityId"]).isEqualTo("task")
  }

  // Failure

  @Test
  fun `a failed task comes again after its pause, with one retry less`() = application {
    val process = deployed(TestModel.bpmn("service-task").with("retries=\"3\"", "retries=\"3\" retryBackoff=\"PT3S\""))
    val tasks = Tasks { if (it.information.meta["retries"] == "3") completion.failTask(FailTaskCmd(it.taskId, "no money", "account 4711")) }
    subscribe(process.id, tasks)
    engine.client.startInstance(process.id)

    val (first, second) = tasks.await(2).let { tasks.all }

    assertThat(second.information.meta["retries"]).isEqualTo("2")
    assertThat(Duration.between(first.at, second.at)).isBetween(Duration.ofMillis(2_500), Duration.ofSeconds(60))
    assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.COMPLETE)
    assertThat(engine.client.job(first.taskId.toLong())?.lastFailureMessage).isEqualTo("no money: account 4711")
  }

  @Test
  fun `the command overrides the retries and the pause of the model`() = application {
    val process = deployed(TestModel.bpmn("service-task").with("retries=\"3\"", "retries=\"3\" retryBackoff=\"PT1H\""))
    val tasks = Tasks { if (it.information.meta["retries"] == "3") completion.failTask(FailTaskCmd(it.taskId, "a", null, 7, Duration.ofMillis(100))) }
    subscribe(process.id, tasks)
    engine.client.startInstance(process.id)

    val (first, second) = tasks.await(2).let { tasks.all }

    assertThat(second.information.meta["retries"]).isEqualTo("7")
    // A fraction of a second is rounded up.
    assertThat(Duration.between(first.at, second.at)).isGreaterThan(Duration.ofMillis(900))
  }

  @Test
  fun `a task without retries left becomes an incident, and so does one whose command says so`() = application {
    listOf("retries=\"1\"" to null, "retries=\"3\"" to 0).forEach { (model, count) ->
      val process = deployed(TestModel.bpmn("service-task").with("retries=\"3\"", model))
      assertThat(failOnce(process, count)).isEqualTo(JobState.FAILED)
    }
  }

  @Test
  fun `a model that names no retries has one attempt, and its first failure is an incident`() = application {
    val process = deployed(TestModel.bpmn("service-task").with(" retries=\"3\"", ""))

    assertThat(failOnce(process, null)).isEqualTo(JobState.FAILED)
  }

  /** Fails the task of an instance, and returns what became of the job. There has to be an incident when it failed for good. */
  private fun ApplicationUnderTest.failOnce(process: TestModel, retryCount: Int?): JobState? {
    val tasks = Tasks()
    subscribe(process.id, tasks)
    val instance = engine.client.startInstance(process.id).key
    val task = tasks.await().taskId
    completion.failTask(FailTaskCmd(task, "no money", null, retryCount, null)).get()
    assertThat(engine.client.incidents(instance).items).hasSize(1)
    return engine.client.job(task.toLong())?.state
  }

  @Test
  fun `the failure of a superseded delivery fails its future and leaves the current one alone`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (before, now) = Tasks() to Tasks()
    val subscription = subscribe(process.id, before)
    engine.client.startInstance(process.id)
    val task = before.await().taskId
    unsubscribe(subscription)
    ApplicationUnderTest(engine).use { other ->
      other.start().subscribe(process.id, now)
      // Frees the lock of the first one, so that the other application gets the job.
      engine.client.failJob(task.toLong(), JobFailure("somebody else", retries = 3, clientId = clientId))
      now.await()

      val future = completion.failTask(FailTaskCmd(task, "too late", null))

      assertThatThrownBy { future.get() }.cause().isInstanceOf(ZenBpmException.Gone::class.java).hasMessageContaining("another delivery of it is the current one")
      assertThat(now.ended).isEmpty()
      val job = engine.client.job(task.toLong())
      assertThat(job?.state).isEqualTo(JobState.ACTIVE)
      assertThat(job?.lastFailureMessage).isEqualTo("somebody else")
      other.completion.completeTask(CompleteTaskCmd(task)).get()
      assertThat(now.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
    }
  }

  private fun application(test: ApplicationUnderTest.() -> Unit) = ApplicationUnderTest(engine).use { it.start().test() }

  /** An instance that waits at the second task, and the handler that got it. */
  private fun ApplicationUnderTest.shipping(tasks: Tasks = Tasks()): Pair<Long, Tasks> {
    val process = deployed(TestModel.bpmn("two-tasks"))
    subscribe("${process.id}-charge", Tasks { completion.completeTask(CompleteTaskCmd(it.taskId)) })
    subscribe("${process.id}-ship", tasks)
    return (engine.client.startInstance(process.id, mapOf("before" to true)).key to tasks).also { tasks.await() }
  }

  private fun elements(instance: Long) = engine.client.history(instance).items.map { it.elementId }

  private fun deployed(model: TestModel) = model.also { engine.client.deployProcess(it.content) }
}
