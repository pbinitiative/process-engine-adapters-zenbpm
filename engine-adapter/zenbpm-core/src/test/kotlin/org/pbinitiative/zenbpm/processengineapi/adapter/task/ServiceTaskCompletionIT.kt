/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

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
internal class ServiceTaskCompletionIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `the variables an output mapping names are in the instance, and no other name of the payload is`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (instance, tasks) = waiting(process)

    completion.completeTask(CompleteTaskCmd(tasks.await().taskId, mapOf("result" to mapOf("paid" to true), "note" to "x"))).get()

    val ended = engine.client.instance(instance)
    assertThat(ended?.state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(ended?.variables).isEqualTo(mapOf("result" to mapOf("paid" to true)))
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @Test
  fun `without an output mapping the completion succeeds, and its payload stays at the job`() = application {
    val process = deployed(TestModel.bpmn("service-task").with("<zenbpm:output source=\"=result\" target=\"result\"/>", ""))
    val (instance, tasks) = waiting(process)

    completion.completeTask(CompleteTaskCmd(tasks.await().taskId, mapOf("result" to 1))).get()

    val ended = engine.client.instance(instance)
    assertThat(ended?.state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(ended?.variables).isEmpty()
    assertThat(engine.client.job(tasks.await().taskId.toLong())?.outputVariables).isEqualTo(mapOf("result" to 1))
  }

  @Test
  fun `a variable leaves a sub-process only where the sub-process maps it as well`() = application {
    val process = deployed(TestModel.bpmn("sub-process-outputs"))
    val (instance, tasks) = waiting(process)

    completion.completeTask(CompleteTaskCmd(tasks.await().taskId, mapOf("handedOn" to 1, "kept" to 2))).get()

    assertThat(engine.client.instance(instance)?.variables).isEqualTo(mapOf("handedOn" to 1))
    assertThat(tasks.await().instance).isEqualTo("$instance")
  }

  @Test
  fun `a task that is completed twice is accepted twice, and the instance moves on once`() = application {
    val process = deployed(TestModel.bpmn("two-tasks"))
    val tasks = Tasks()
    subscribe("${process.id}-charge", tasks)
    val instance = engine.client.startInstance(process.id).key
    val task = tasks.await().taskId

    completion.completeTask(CompleteTaskCmd(task, mapOf("receipt" to 1))).get()
    completion.completeTask(CompleteTaskCmd(task, mapOf("receipt" to 2))).get()

    assertThat(engine.client.history(instance).items.map { it.elementId }).containsOnlyOnce("ship")
    assertThat(engine.client.instance(instance)?.variables).isEqualTo(mapOf("receipt" to 1))
    assertThat(tasks.ended).hasSize(1)
  }

  @Test
  fun `a task whose instance was cancelled fails the future and ends with delete`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (instance, tasks) = waiting(process)
    val task = tasks.await().taskId
    engine.requests.cancel(instance)

    val future = completion.completeTask(CompleteTaskCmd(task))

    assertThatThrownBy { future.get() }.hasCauseInstanceOf(ZenBpmException.Gone::class.java)
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.DELETE)
    assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.TERMINATED)
  }

  /** 2^53 + 1 is the first integer a 64-bit float cannot hold. */
  @Test
  fun `an integer above two to the fifty-third comes back rounded, and one below as it was`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (instance, tasks) = waiting(process)

    completion.completeTask(CompleteTaskCmd(tasks.await().taskId, mapOf("result" to listOf(9_007_199_254_740_993, 9_007_199_254_740_991)))).get()

    assertThat(engine.client.instance(instance)?.variables).isEqualTo(mapOf("result" to listOf(9_007_199_254_740_992, 9_007_199_254_740_991)))
  }

  @Test
  fun `a completion with more than four mebibytes is answered 500, and the task can be completed with less`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (instance, tasks) = waiting(process)
    val task = tasks.await().taskId

    val future = completion.completeTask(CompleteTaskCmd(task, mapOf("result" to "x".repeat(4 * 1024 * 1024))))

    assertThatThrownBy { future.get() }.cause().isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(500) }
    assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.ACTIVE)
    assertThat(tasks.ended).isEmpty()
    completion.completeTask(CompleteTaskCmd(task, mapOf("result" to "x".repeat(4 * 1024 * 1024 - 1024)))).get()
    assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  @Test
  fun `a value that cannot be written as JSON fails the future, and the task can still be completed`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (instance, tasks) = waiting(process)
    val task = tasks.await().taskId

    val future = completion.completeTask(CompleteTaskCmd(task, mapOf("bad" to Any())))

    assertThatThrownBy { future.get() }.cause().isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("bad")
    assertThat(tasks.ended).isEmpty()
    completion.completeTask(CompleteTaskCmd(task)).get()
    assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  @Test
  fun `a task delivered to another application instance can be completed here`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (instance, tasks) = waiting(process)
    val task = tasks.await().taskId

    ApplicationUnderTest(engine).use { it.completion.completeTask(CompleteTaskCmd(task)).get() }

    assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(tasks.ended).isEmpty()
  }

  private fun application(test: ApplicationUnderTest.() -> Unit) = ApplicationUnderTest(engine).use { it.start().test() }

  /** An instance that waits at its task, and the handler that got it. */
  private fun ApplicationUnderTest.waiting(process: TestModel): Pair<Long, Tasks> {
    val tasks = Tasks()
    subscribe(process.id, tasks)
    return (engine.client.startInstance(process.id).key to tasks).also { tasks.await() }
  }

  private fun deployed(model: TestModel) = model.also { engine.client.deployProcess(it.content) }
}
