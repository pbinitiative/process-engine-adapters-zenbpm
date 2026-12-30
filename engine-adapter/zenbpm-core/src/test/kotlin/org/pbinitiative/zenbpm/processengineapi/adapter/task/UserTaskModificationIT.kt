/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AssignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.UnassignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeDatesModifyTaskCmd.SetDueDateTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.DeletePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.UpdatePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.CompositeModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.ModifyTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.failure
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.within
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class UserTaskModificationIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  // Assignment

  @Test
  fun `the next delivery has the new assignee, and none after the assignment is taken back`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id, mapOf("clerk" to "kermit"))
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      listOf(AssignTaskCmd(task, "piggy"), AssignTaskCmd(task, "piggy"), UnassignTaskCmd(task)).forEach { update(it); look(2) }

      assertThat(tasks.all.map { it.information.reason to it.assignee }).containsExactly("create" to "kermit", "assign" to "piggy", "assign" to null)
      assertThat(tasks.all.last().information.meta).doesNotContainKey("assignee")
    }
  }

  @Test
  fun `a service task is not assigned`() {
    val process = deployed("service-task")
    engine.client.startInstance(process.id)
    val job = engine.client.jobs(JobFilter(process.id)).items.single()
    application(process) {
      assertThat(failureOf(AssignTaskCmd("${job.key}", "piggy"))).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no user task")
    }
    assertThat(engine.client.job(job.key)).isEqualTo(job)
  }

  @Test
  fun `a task of a cancelled instance is not assigned, and its end is told`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("clerk" to "kermit")).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId
      engine.requests.cancel(instance)

      assertThat(failureOf(AssignTaskCmd(task, "piggy"))).isInstanceOf(ZenBpmException.Gone::class.java).hasMessageContaining("terminated")

      assertThat(tasks.ended.single().reason).isEqualTo("delete")
      assertThat(engine.client.job(task.toLong())?.assignee).isEqualTo("kermit")
      // The engine itself would not mind.
      engine.client.assignJob(task.toLong(), "piggy")
      assertThat(engine.client.job(task.toLong())?.assignee).isEqualTo("piggy")
    }
  }

  // Payload

  @Test
  fun `the next delivery has the updated variable and lacks the deleted ones, and so has the instance`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("amount" to 7, "note" to "old", "remark" to "old")).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      update(UpdatePayloadTaskCmd(task, mapOf("amount" to 8, "added" to listOf(1, null))))
      look(2)
      // The second one does not exist.
      update(DeletePayloadTaskCmd(task, listOf("note", "nothing", "remark")))
      look(2)

      val changed = mapOf("amount" to 8, "added" to listOf(1, null))
      assertThat(tasks.reasons).containsExactly("create", "update", "update")
      assertThat(tasks.all[1].payload).isEqualTo(changed + mapOf("note" to "old", "remark" to "old", "tenfold" to 70))
      assertThat(tasks.all[2].payload).isEqualTo(changed + mapOf("tenfold" to 70))
      // The job still has them, and the instance has not: the payload is not the task's own.
      assertThat(engine.client.job(task.toLong())?.inputVariables).containsEntry("note", "old").containsEntry("amount", 7)
      assertThat(engine.client.instance(instance)?.variables).isEqualTo(changed)
      // The second look at the payload finds nothing new.
      ahead = Duration.ofSeconds(2)
      look(2)
      assertThat(tasks.all).hasSize(3)
    }
  }

  @Test
  fun `an input mapping onto the name of a process variable is hidden by it`() {
    val process = deployed(TestModel.bpmn("user-task").with("target=\"tenfold\"", "target=\"amount\""))
    engine.client.startInstance(process.id, mapOf("amount" to 7))
    application(process) {
      val tasks = Tasks().also { subscribe(it) }

      look()

      assertThat(tasks.all.single().payload).isEqualTo(mapOf("amount" to 7))
      assertThat(engine.client.job(tasks.all.single().taskId.toLong())?.inputVariables).containsEntry("amount", 70)
    }
  }

  @Test
  fun `an output mapping reads the value from before the change, unless the completion has the name`() {
    val process = deployed("user-task")
    listOf(emptyMap(), mapOf("result" to "new")).map { payload ->
      val instance = engine.client.startInstance(process.id, mapOf("result" to "old")).key
      application(process) {
        val tasks = Tasks().also { subscribe(it, restrictions = mapOf("processInstanceId" to "$instance")) }
        look()
        val task = tasks.all.single().taskId

        update(UpdatePayloadTaskCmd(task, mapOf("result" to "new")))
        assertThat(engine.client.instance(instance)?.variables).containsEntry("result", "new")
        completion.completeTask(CompleteTaskCmd(task, payload)).get(30, TimeUnit.SECONDS)
      }
      engine.client.instance(instance)?.variables?.get("result")
    }.let { assertThat(it).containsExactly("old", "new") }
  }

  @Test
  fun `a change in a sub-process stays there, unless the sub-process maps it`() {
    val process = deployed("user-task-in-sub-process")
    val instance = engine.client.startInstance(process.id, mapOf("handedOn" to 1, "kept" to 1)).key
    engine.awaitJobs(process)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      update(UpdatePayloadTaskCmd(task, mapOf("handedOn" to 2, "kept" to 2)))
      look()
      assertThat(tasks.all.last().payload).containsEntry("handedOn", 2).containsEntry("kept", 2)
      assertThat(engine.client.instance(instance)?.variables).containsEntry("handedOn", 1).containsEntry("kept", 1)
      completion.completeTask(CompleteTaskCmd(task)).get(30, TimeUnit.SECONDS)

      eventually { engine.client.instance(instance)?.state == ProcessInstanceState.COMPLETED }
      assertThat(engine.client.instance(instance)?.variables).containsEntry("handedOn", 2).containsEntry("kept", 1)
    }
  }

  @Test
  fun `at a multi-instance element a change is seen by all iterations and lost at the end, and what is an iteration's own is refused`() {
    val process = deployed("user-task-per-item")
    val instance = engine.client.startInstance(process.id, mapOf("items" to listOf("a", "b"), "customer" to "x")).key
    engine.awaitJobs(process, 2)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val ids = tasks.all.map { it.taskId }

      listOf(UpdatePayloadTaskCmd(ids[0], mapOf("item" to "c")), DeletePayloadTaskCmd(ids[0], listOf("mapped"))).forEach {
        assertThat(failureOf(it)).isInstanceOf(UnsupportedOperationException::class.java)
      }
      update(UpdatePayloadTaskCmd(ids[0], mapOf("customer" to "y", "noted" to 1)))
      // The other task is not told, and has it all the same: a new subscription gets it.
      look()
      assertThat(tasks.all.drop(2).map { it.taskId to it.information.reason }).containsExactly(ids[0] to "update")
      val later = Tasks()
      UserTaskApplication(engine.commands, process.id).use { it.subscribe(later); it.look() }
      assertThat(later.all).hasSize(2).allSatisfy { assertThat(it.payload).containsEntry("customer", "y").containsEntry("noted", 1).containsEntry("mapped", "x") }
      assertThat(later.all.map { it.payload["item"] }).containsExactlyInAnyOrder("a", "b")

      ids.forEach { completion.completeTask(CompleteTaskCmd(it, mapOf("result" to 1))).get(30, TimeUnit.SECONDS) }
      eventually { engine.client.instance(instance)?.state == ProcessInstanceState.COMPLETED }
      assertThat(engine.client.instance(instance)?.variables).containsEntry("customer", "x").doesNotContainKey("noted")
    }
  }

  @Test
  fun `beside a branch that failed a variable is set and none is deleted`() {
    val process = deployed("user-task-beside-call")
    val instance = engine.client.startInstance(process.id, mapOf("a" to 1, "b" to 1)).key
    eventually { engine.client.instance(instance)?.state == ProcessInstanceState.FAILED }
    engine.awaitJobs(process)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      update(AssignTaskCmd(task, "piggy"))
      update(UpdatePayloadTaskCmd(task, mapOf("a" to 2)))
      assertThat(failureOf(DeletePayloadTaskCmd(task, listOf("b")))).isInstanceOfSatisfying(ZenBpmException::class.java) { assertThat(it.status).isEqualTo(409) }

      look()
      assertThat(tasks.all.last().payload).isEqualTo(mapOf("a" to 2, "b" to 1))
      assertThat(tasks.ended).isEmpty()
    }
  }

  // Several changes at once

  @Test
  fun `a composite with a part that is not supported leaves the task as it was`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id, mapOf("clerk" to "kermit"))
    val job = engine.client.jobs(JobFilter(process.id)).items.single()
    application(process) {
      assertThatThrownBy { modification.update(CompositeModifyTaskCmd("${job.key}", listOf(AssignTaskCmd("${job.key}", "piggy"), SetDueDateTaskCmd("${job.key}", OffsetDateTime.now())))) }
        .isInstanceOf(UnsupportedOperationException::class.java)
    }
    assertThat(engine.client.job(job.key)).isEqualTo(job)
  }

  @Test
  fun `a composite with a value that cannot be written as JSON leaves the task as it was`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id, mapOf("clerk" to "kermit"))
    val job = engine.client.jobs(JobFilter(process.id)).items.single()
    application(process) {
      assertThat(failureOf(CompositeModifyTaskCmd("${job.key}", listOf(AssignTaskCmd("${job.key}", "piggy"), UpdatePayloadTaskCmd("${job.key}", mapOf("bad" to Any()))))))
        .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("bad")
    }
    assertThat(engine.client.job(job.key)).isEqualTo(job)
  }

  @Test
  fun `a composite of an assignment and a change of the payload is told once`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id, mapOf("amount" to 7))
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()
      val task = tasks.all.single().taskId

      update(CompositeModifyTaskCmd(task, listOf(AssignTaskCmd(task, "piggy"), UpdatePayloadTaskCmd(task, mapOf("amount" to 8)))))
      look(2)

      assertThat(tasks.all.drop(1).map { Triple(it.information.reason, it.assignee, it.payload["amount"]) }).containsExactly(Triple("assign", "piggy", 8))
    }
  }

  private fun UserTaskApplication.update(cmd: ModifyTaskCmd) = modification.update(cmd).within()

  private fun UserTaskApplication.failureOf(cmd: ModifyTaskCmd): Throwable = modification.update(cmd).failure()

  private fun application(process: TestModel, test: UserTaskApplication.() -> Unit) = UserTaskApplication(engine.commands, process.id).use(test)

  private fun deployed(name: String) = deployed(TestModel.bpmn(name))

  private fun deployed(model: TestModel) = model.also { engine.client.deployProcess(it.content) }
}
