/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel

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

  private fun application(test: ApplicationUnderTest.() -> Unit) = ApplicationUnderTest(engine).use { it.start().test() }

  /** An instance that waits at the second task, and the handler that got it. */
  private fun ApplicationUnderTest.shipping(): Pair<Long, Tasks> {
    val process = deployed(TestModel.bpmn("two-tasks"))
    val tasks = Tasks()
    subscribe("${process.id}-charge", Tasks { completion.completeTask(CompleteTaskCmd(it.taskId)) })
    subscribe("${process.id}-ship", tasks)
    return (engine.client.startInstance(process.id, mapOf("before" to true)).key to tasks).also { tasks.await() }
  }

  private fun elements(instance: Long) = engine.client.history(instance).items.map { it.elementId }

  private fun deployed(model: TestModel) = model.also { engine.client.deployProcess(it.content) }
}
