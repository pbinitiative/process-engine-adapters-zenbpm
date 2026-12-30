/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.DeletePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.task.LaggingEngine.Answer
import org.pbinitiative.zenbpm.processengineapi.adapter.within

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class UserTaskTerminationIT {

  private val lagging = LaggingEngine()
  private val engine = EngineUnderTest(lagging.address)

  @AfterEach
  fun reset() {
    lagging.change = { _, answer -> answer }
  }

  @AfterAll
  fun close() {
    engine.close()
    lagging.close()
  }

  // On the engine as it is

  @Test
  fun `the task of a cancelled instance is terminated at the next look, once, with what the application was told of it`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("clerk" to "kermit")).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look(2)
      assertThat(tasks.ended).isEmpty()

      engine.requests.cancel(instance)
      look()

      assertThat(tasks.ended.single().meta).isEqualTo(tasks.all.single().information.meta + ("reason" to "delete"))
      assertThat(tasks.ended.single().taskId).isEqualTo(tasks.all.single().taskId)
      assertThat(repository.getActiveSubscriptionForTask(tasks.all.single().taskId)).isNull()
      look(3)
      assertThat(tasks.ended).hasSize(1)
      assertThat(openTasks.isEmpty).isTrue()
    }
  }

  @Test
  fun `a task that an interrupting boundary event leaves is terminated`() {
    val process = deployed("user-task-exits")
    engine.client.startInstance(process.id, mapOf("order" to "1"))
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      engine.client.publishMessage(process.id, "1")
      look()

      assertThat(tasks.ended.single().reason).isEqualTo("delete")
    }
  }

  @Test
  fun `a task that is completed at the engine is terminated as completed`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      engine.client.completeJob(tasks.all.single().taskId.toLong())
      look()

      assertThat(tasks.ended.single().reason).isEqualTo("complete")
    }
  }

  @Test
  fun `a task that failed comes again when its incident is resolved`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val job = tasks.all.single().taskId.toLong()

      engine.client.failJob(job, JobFailure("nobody catches it", errorCode = "unknown"))
      look()
      assertThat(tasks.ended.single().reason).isEqualTo("delete")
      // Before two looks have passed that would forget the task.
      engine.resolveIncidents(instance)

      eventually { look(); tasks.all.size == 2 }
      assertThat(tasks.all.map { it.taskId to it.information.reason }).containsExactly("$job" to "create", "$job" to "create")
    }
  }

  @Test
  fun `a task that comes again has the inputs the engine mapped anew, also one the application had deleted`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("amount" to 7)).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId
      modification.update(DeletePayloadTaskCmd(task, listOf("tenfold"))).within()
      look()
      assertThat(tasks.all.last().payload).isEqualTo(mapOf("amount" to 7))

      completion.completeTaskByError(CompleteTaskByErrorCmd(task, "unknown", null)).within()
      engine.client.setVariables(instance, mapOf("amount" to 8))
      engine.resolveIncidents(instance)
      eventually { look(); tasks.all.size == 3 }

      assertThat(tasks.reasons).containsExactly("create", "update", "create")
      assertThat(tasks.all.last().payload).isEqualTo(mapOf("amount" to 8, "tenfold" to 80))
    }
  }

  @Test
  fun `the end of a task is told to the handler that had it, although its subscription is over, and to nobody who never had it`() {
    val process = deployed("user-task")
    val (first, second) = List(2) { engine.client.startInstance(process.id).key }
    application(process) {
      val (before, after) = Tasks() to Tasks()
      val subscription = subscribe(before)
      look()
      unsubscribe(subscription)
      engine.requests.cancel(first)
      look()

      subscribe(after)
      look()
      engine.requests.cancel(second)
      look()

      assertThat(before.ended.map { it.meta["processInstanceId"] }).containsExactly("$first")
      assertThat(after.ended.map { it.meta["processInstanceId"] }).containsExactly("$second")
    }
  }

  // As a node answers that lags behind

  @Test
  fun `a task that a page skips is not terminated while its job is active`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      lagging.change = { request, answer -> if (request == LIST) Answer(200, NOTHING) else answer }
      look(3)
      lagging.change = { _, answer -> answer }
      look()

      assertThat(tasks.ended).isEmpty()
      assertThat(tasks.reasons).containsExactly("create")
    }
  }

  @Test
  fun `a task that ended is not delivered while an old list still has it`() {
    listOf("complete", "complete and go on", "cancel").forEach { end ->
      // The second one fails behind the task, so its instance does not end with it, which alone would keep the task away.
      val outlives = end == "complete and go on"
      val process = deployed(if (outlives) "user-task-exits" else "user-task")
      val instance = engine.client.startInstance(process.id, mapOf("order" to "1", "stuck" to true)).key
      application(process) {
        val tasks = Tasks().also { subscribe(it) }
        lateinit var old: Answer
        lagging.change = { request, answer -> if (request == LIST) answer.also { old = it } else answer }
        look()

        val job = tasks.all.single().taskId.toLong()
        if (end == "cancel") engine.requests.cancel(instance) else engine.client.completeJob(job)
        if (outlives) assertThat(engine.client.instance(instance)?.state).isNotIn(ProcessInstanceState.COMPLETED, ProcessInstanceState.TERMINATED)
        lagging.change = { _, answer -> answer }
        look()
        lagging.change = { request, answer -> if (request == LIST) old else answer }
        look()
        assertThat(openTasks.isEmpty).isFalse()
        lagging.change = { _, answer -> answer }
        look(2)

        assertThat(tasks.all).hasSize(1)
        assertThat(tasks.ended).hasSize(1)
        assertThat(openTasks.isEmpty).isTrue()
      }
    }
  }

  @Test
  fun `one answer that the engine has no such job ends nothing, and two in a row do`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val unknown = { request: String, answer: Answer ->
        when {
          request == LIST -> Answer(200, NOTHING)
          request.startsWith("GET /v1/jobs/") -> Answer(404, """{"code":"NOT_FOUND","message":"no such job"}""")
          else -> answer
        }
      }

      repeat(2) {
        lagging.change = unknown
        look()
        lagging.change = { _, answer -> answer }
        look()
      }
      assertThat(tasks.ended).isEmpty()
      lagging.change = unknown
      look(2)

      assertThat(tasks.ended.single().reason).isEqualTo("delete")
    }
  }

  @Test
  fun `a look that fails ends nothing, and the next one is right`() {
    val process = deployed("user-task")
    val (first, second) = List(2) { engine.client.startInstance(process.id).key }
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      engine.requests.cancel(first)

      listOf(LIST, "GET /v1/jobs/").forEach { broken ->
        lagging.change = { request, answer -> if (request.startsWith(broken)) Answer(500, """{"code":"INTERNAL","message":"no"}""") else answer }
        look()
        assertThat(tasks.ended).isEmpty()
      }
      lagging.change = { _, answer -> answer }
      look()

      assertThat(tasks.ended.single().meta["processInstanceId"]).isEqualTo("$first")
      assertThat(tasks.all.map { it.instance }).containsExactlyInAnyOrder("$first", "$second")
    }
  }

  private fun application(process: TestModel, test: UserTaskApplication.() -> Unit) = UserTaskApplication(engine.commands, process.id).use(test)

  private fun deployed(name: String) = TestModel.bpmn(name).also { engine.client.deployProcess(it.content) }

  private companion object {
    const val LIST = "GET /v1/jobs"
    const val NOTHING = """{"partitions":[],"page":1,"size":100,"count":0,"totalCount":0}"""
  }
}
