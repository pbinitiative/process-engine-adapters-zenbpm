/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class UserTaskCompletionIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `the instance moves on with what the output mappings name, and the task ends once`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("amount" to 7)).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      completion.completeTask(CompleteTaskCmd(task, mapOf("result" to "approved", "remark" to "lost"))).within()
      assertThat(tasks.ended.map { it.taskId to it.reason }).containsExactly(task to "complete")
      look(3)

      assertThat(tasks.ended).hasSize(1)
      assertThat(tasks.all).hasSize(1)
      assertThat(openTasks.isEmpty).isTrue()
      val row = checkNotNull(engine.client.instance(instance))
      assertThat(row.state).isEqualTo(ProcessInstanceState.COMPLETED)
      assertThat(row.variables).isEqualTo(mapOf("amount" to 7, "result" to "approved"))
    }
  }

  @Test
  fun `a handler completes its own task and waits for it`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id)
    application(process) {
      val tasks = Tasks { completion.completeTask(CompleteTaskCmd(it.taskId)).within() }.also { subscribe(it) }

      look(3)

      assertThat(tasks.all).hasSize(1)
      assertThat(tasks.ended.single().reason).isEqualTo("complete")
    }
  }

  @Test
  fun `a service task is refused, and its job is as it was`() {
    val process = deployed("service-task")
    engine.client.startInstance(process.id)
    val job = engine.client.jobs(JobFilter(process.id)).items.single()
    application(process) {
      assertThat(completion.completeTask(CompleteTaskCmd("${job.key}")).failure()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no user task")
    }
    assertThat(engine.client.job(job.key)).isEqualTo(job)
  }

  @Test
  fun `a completion that is repeated is accepted, and one of a cancelled task is not`() {
    val process = deployed("user-task")
    val (completed, cancelled) = List(2) { engine.client.startInstance(process.id).key }
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val ids = tasks.all.associate { it.instance to it.taskId }

      repeat(2) { completion.completeTask(CompleteTaskCmd(ids.getValue("$completed"))).within() }
      engine.requests.cancel(cancelled)
      assertThat(completion.completeTask(CompleteTaskCmd(ids.getValue("$cancelled"))).failure()).isInstanceOf(ZenBpmException.Gone::class.java)

      assertThat(tasks.ended.map { it.taskId to it.reason }).containsExactly(ids.getValue("$completed") to "complete", ids.getValue("$cancelled") to "delete")
    }
  }

  @Test
  fun `a completion succeeds although the next step fails`() {
    val process = deployed("user-task-exits")
    val instance = engine.client.startInstance(process.id, mapOf("order" to "1", "stuck" to true)).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      completion.completeTask(CompleteTaskCmd(tasks.all.single().taskId)).within()

      assertThat(tasks.ended.single().reason).isEqualTo("complete")
      eventually { engine.client.instance(instance)?.state == ProcessInstanceState.FAILED }
    }
  }

  @Test
  fun `a task beside a branch that failed cannot be completed until the incident is resolved`() {
    val process = deployed("user-task-beside-call")
    val instance = engine.client.startInstance(process.id).key
    eventually { engine.client.instance(instance)?.state == ProcessInstanceState.FAILED }
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      assertThat(completion.completeTask(CompleteTaskCmd(task, mapOf("result" to 1))).failure())
        .isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("resolve the instance's incidents first")
      look()
      assertThat(tasks.ended).isEmpty()
      assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.ACTIVE)

      deployCalled(process)
      engine.resolveIncidents(instance)
      completion.completeTask(CompleteTaskCmd(task, mapOf("result" to 1))).within()

      assertThat(tasks.ended.single().reason).isEqualTo("complete")
      eventually { engine.client.instance(instance)?.state == ProcessInstanceState.COMPLETED }
      assertThat(engine.client.instance(instance)?.variables).containsEntry("result", 1)
    }
  }

  private fun CompletableFuture<*>.within() = get(30, TimeUnit.SECONDS)

  private fun CompletableFuture<*>.failure(): Throwable = runCatching { within() }.exceptionOrNull().let { checkNotNull((it as ExecutionException).cause) }

  /** The process whose absence made the other branch fail. This one waits for nothing. */
  private fun deployCalled(process: TestModel) {
    val called = TestModel.bpmn("signal-start-end").let { it.with("id=\"${it.id}\"", "id=\"${process.id}-called\"") }
    engine.client.deployProcess(called.content)
  }

  private fun application(process: TestModel, test: UserTaskApplication.() -> Unit) = UserTaskApplication(engine.commands, process.id).use(test)

  private fun deployed(name: String) = TestModel.bpmn(name).also { engine.client.deployProcess(it.content) }
}
