/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AssignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.UnassignTaskCmd
import dev.bpmcrafters.processengineapi.task.ModifyTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.util.concurrent.ExecutionException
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

  private fun UserTaskApplication.update(cmd: ModifyTaskCmd) = modification.update(cmd).get(30, TimeUnit.SECONDS)

  private fun UserTaskApplication.failureOf(cmd: ModifyTaskCmd): Throwable =
    runCatching { update(cmd) }.exceptionOrNull().let { checkNotNull((it as ExecutionException).cause) }

  private fun application(process: TestModel, test: UserTaskApplication.() -> Unit) = UserTaskApplication(engine.commands, process.id).use(test)

  private fun deployed(name: String) = TestModel.bpmn(name).also { engine.client.deployProcess(it.content) }
}
