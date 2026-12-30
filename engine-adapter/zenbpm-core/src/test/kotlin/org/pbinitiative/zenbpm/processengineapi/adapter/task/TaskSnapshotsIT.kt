/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.DeletePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel

/** A task as somebody sees it who has no delivery. */
internal class TaskSnapshotsIT {

  private val engine = EngineUnderTest()

  @AfterEach
  fun close() = engine.close()

  @Test
  fun `what the application deleted stays deleted, also when no look comes by and when looks do not list the task`() {
    val repository = ConcurrentSubscriptionRepository()
    val process = deployed("user-task")
    engine.client.startInstance(process.id, mapOf("amount" to 1, "obsolete" to true))
    val task = "${job(process).key}"

    fun payloadAfterDeletion(openTasks: OpenUserTasks, looks: Int): Map<String, Any?> {
      ZenBpmUserTaskModificationApiImpl(engine.commands, openTasks).update(DeletePayloadTaskCmd(task, listOf("obsolete"))).get()
      // It looks for tasks of another type.
      PullUserTaskDelivery(engine.commands.calls, repository, openTasks, setOf("other")).let { delivery -> repeat(looks) { delivery.refresh() } }
      return snapshots(openTasks).payloadOf(task)
    }

    listOf(0, 5).forEach { looks ->
      assertThat(payloadAfterDeletion(OpenUserTasks(repository, keepsAll = true), looks)).describedAs("$looks looks").doesNotContainKey("obsolete").containsEntry("tenfold", 10)
    }
    // The copy the engine keeps, for somebody who does not ask for more.
    assertThat(payloadAfterDeletion(OpenUserTasks(repository), 0)).containsEntry("obsolete", true)
  }

  @Test
  fun `a job tells which kind of task it is, and has the meta and the payload of that kind`() {
    val service = deployed("service-task").also { engine.client.startInstance(it.id, mapOf("amount" to 1)) }
    val user = deployed("user-task").also { engine.client.startInstance(it.id, mapOf("amount" to 1, "clerk" to "ann")) }
    val snapshots = snapshots(OpenUserTasks(ConcurrentSubscriptionRepository()))

    assertThat(snapshots.isUserTask(job(service))).isFalse()
    assertThat(snapshots.isUserTask(job(user))).isTrue()
    assertThat(snapshots.informationOf(job(service))!!.meta)
      .containsEntry("topicName", service.id).containsEntry(TaskInformation.RETRIES, "3").containsEntry(CommonRestrictions.ACTIVITY_ID, "task").doesNotContainKey("assignee")
    assertThat(snapshots.informationOf(job(user))!!.meta).containsEntry("assignee", "ann").containsEntry(CommonRestrictions.PROCESS_DEFINITION_KEY, user.id).doesNotContainKey("topicName")
    assertThat(snapshots.payloadOf("${job(service).key}")).isEqualTo(mapOf("amount" to 1))
    assertThat(snapshots.payloadOf("${job(user).key}")).isEqualTo(mapOf("amount" to 1, "clerk" to "ann", "tenfold" to 10))
  }

  @Test
  fun `a job whose instance a node does not know tells nothing, and nobody waits`() {
    ListedTasks().use { tasks ->
      tasks.instance = { null }
      val calls = tasks.commands.calls

      assertThat(TaskSnapshots(calls, JobEnricher(calls), OpenUserTasks(ConcurrentSubscriptionRepository())).informationOf(ListedTasks.userTask(1))).isNull()

      assertThat(tasks.requests).containsExactly("instance 1001")
    }
  }

  @Test
  fun `a task that is not there has no payload`() {
    val snapshots = snapshots(OpenUserTasks(ConcurrentSubscriptionRepository()))

    assertThatThrownBy { snapshots.payloadOf("1") }.isInstanceOf(NoSuchElementException::class.java).hasMessage("The engine has no task 1.")
    assertThatThrownBy { snapshots.payloadOf("order-1") }.isInstanceOf(IllegalArgumentException::class.java)
  }

  private fun snapshots(openTasks: OpenUserTasks) = TaskSnapshots(engine.commands.calls, JobEnricher(engine.commands.calls), openTasks)

  private fun job(process: TestModel) = engine.awaitJobs(process).let { engine.client.jobs(JobFilter(process.id)).items.single() }

  private fun deployed(name: String) = TestModel.bpmn(name).also { engine.client.deployProcess(it.content) }
}
