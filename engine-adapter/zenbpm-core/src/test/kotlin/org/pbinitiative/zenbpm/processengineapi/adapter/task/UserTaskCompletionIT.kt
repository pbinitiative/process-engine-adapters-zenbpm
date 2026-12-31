/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.failure
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.within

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
  fun `a value that cannot be written as JSON fails the future, and the task can still be completed`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      assertThat(completion.completeTask(CompleteTaskCmd(task, mapOf("bad" to Any()))).failure()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("bad")
      assertThat(tasks.ended).isEmpty()
      completion.completeTask(CompleteTaskCmd(task)).within()

      assertThat(tasks.ended.single().reason).isEqualTo("complete")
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
    engine.awaitJobs(process)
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

  @Test
  fun `a task beside a branch whose job failed is completed all the same`() {
    val model = TestModel.bpmn("user-task-beside-call")
    val work = "${model.id}-work"
    val process = model.with("<bpmn:callActivity ", "<bpmn:serviceTask ").with("</bpmn:callActivity>", "</bpmn:serviceTask>")
      .with("<zenbpm:calledElement processId=\"${model.id}-called\"/>", "<zenbpm:taskDefinition type=\"$work\"/>")
    engine.client.deployProcess(process.content)
    val instance = engine.client.startInstance(process.id).key
    engine.awaitJobs(process)
    eventually { engine.client.jobs(JobFilter(work)).items.size == 1 }
    engine.client.failJob(engine.client.jobs(JobFilter(work)).items.single().key, JobFailure("broken", errorCode = "unknown"))
    assertThat(engine.client.incidents(instance).items).hasSize(1)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      completion.completeTask(CompleteTaskCmd(tasks.all.single().taskId, mapOf("result" to 1))).within()

      assertThat(tasks.ended.single().reason).isEqualTo("complete")
      assertThat(engine.client.instance(instance)?.let { it.state to it.variables["result"] }).isEqualTo(ProcessInstanceState.ACTIVE to 1)
    }
  }

  @Test
  fun `an error leaves the task by the event that catches it`() {
    val process = deployed("user-task-exits")
    val instance = engine.client.startInstance(process.id, mapOf("order" to "1")).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      completion.completeTaskByError(CompleteTaskByErrorCmd(tasks.all.single().taskId, "rejected", "too expensive", mapOf("reason" to "price"))).within()
      assertThat(tasks.ended.single().reason).isEqualTo("complete")
      look(3)

      assertThat(tasks.ended).hasSize(1)
      assertThat(openTasks.isEmpty).isTrue()
      val row = checkNotNull(engine.client.instance(instance))
      assertThat(row.state).isEqualTo(ProcessInstanceState.COMPLETED)
      assertThat(row.variables).containsEntry("reason", "price")
      assertThat(engine.client.history(instance).items.map { it.elementId }).contains("end-rejected").doesNotContain("end")
    }
  }

  @Test
  fun `an error nobody catches ends the task, which comes again when the incident is resolved, also at once`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("clerk" to "kermit")).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      completion.completeTaskByError(CompleteTaskByErrorCmd(task, "unknown", null)).within()
      assertThat(tasks.ended.single().reason).isEqualTo("complete")
      assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.FAILED)
      assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.ACTIVE)
      engine.resolveIncidents(instance)
      eventually { look(); tasks.all.size == 2 }

      assertThat(tasks.all.map { Triple(it.taskId, it.information.reason, it.assignee) }).containsExactly(Triple(task, "create", "kermit"), Triple(task, "create", "kermit"))
      completion.completeTask(CompleteTaskCmd(task)).within()
      assertThat(tasks.ended).hasSize(2)
    }
  }

  @Test
  fun `an error whose next step fails has ended the task, and the future fails`() {
    val process = deployed("user-task-exits")
    engine.client.startInstance(process.id, mapOf("order" to "1"))
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      assertThat(completion.completeTaskByError(CompleteTaskByErrorCmd(tasks.all.single().taskId, "stuck", null)).failure())
        .isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("The task has ended")

      assertThat(tasks.ended.single().reason).isEqualTo("delete")
    }
  }

  @Test
  fun `a task beside a branch that failed can be ended with an error`() {
    val process = deployed("user-task-beside-call")
    val instance = engine.client.startInstance(process.id).key
    eventually { engine.client.instance(instance)?.state == ProcessInstanceState.FAILED }
    engine.awaitJobs(process)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      completion.completeTaskByError(CompleteTaskByErrorCmd(tasks.all.single().taskId, "unknown", null)).within()

      assertThat(tasks.ended.single().reason).isEqualTo("complete")
    }
  }

  /** The process whose absence made the other branch fail. This one waits for nothing. */
  private fun deployCalled(process: TestModel) {
    val called = TestModel.bpmn("signal-start-end").let { it.with("id=\"${it.id}\"", "id=\"${process.id}-called\"") }
    engine.client.deployProcess(called.content)
  }

  private fun application(process: TestModel, test: UserTaskApplication.() -> Unit) = UserTaskApplication(engine.commands, process.id).use(test)

  private fun deployed(name: String) = TestModel.bpmn(name).also { engine.client.deployProcess(it.content) }
}
