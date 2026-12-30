/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AssignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.UpdatePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.UserTaskModificationApi
import dev.bpmcrafters.processengineapi.task.support.UserTaskSupport
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.bundle
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.correlation.CorrelationApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.process.StartProcessApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.within

/** The task list of an application: it knows the interfaces of the Process Engine API and nothing else, and keeps its tasks in the [UserTaskSupport] of the API. */
internal class UserTaskProcessIT {

  /** The part of the application. */
  private class TaskList(
    private val deployment: DeploymentApi,
    private val start: StartProcessApi,
    private val subscriptions: TaskSubscriptionApi,
    private val completion: UserTaskCompletionApi,
    private val modification: UserTaskModificationApi,
  ) {
    val tasks = UserTaskSupport()

    fun open(process: TestModel) {
      deployment.deploy(bundle(process)).within()
      tasks.subscribe(subscriptions)
    }

    fun start(process: TestModel, order: String): String = start.startProcess(StartProcessByDefinitionCmd(process.id, mapOf("order" to order))).within().instanceId

    /** The one open task of an order. */
    fun taskOf(order: String): String = tasks.getAllTasks().single { tasks.getPayload(it.taskId)["order"] == order }.taskId

    val openOrders get() = tasks.getAllTasks().map { tasks.getPayload(it.taskId)["order"] }

    fun assign(task: String, assignee: String) = modification.update(AssignTaskCmd(task, assignee)).within()

    fun change(task: String, payload: Map<String, Any?>) = modification.update(UpdatePayloadTaskCmd(task, payload)).within()

    fun complete(task: String) = completion.completeTask(CompleteTaskCmd(task)).within()

    fun reject(task: String) = completion.completeTaskByError(CompleteTaskByErrorCmd(task, "rejected", null)).within()
  }

  @Test
  fun `each look brings a task list up to date, and what the application ends is gone from it at once`() {
    EngineUnderTest().use { engine ->
      val process = TestModel.bpmn("user-task-exits")
      UserTaskApplication(engine.commands, process.id).use { application ->
        val list = taskList(engine, application).also { it.open(process) }
        val instances = listOf("done", "rejected", "cancelled", "kept").associateWith { list.start(process, it).toLong() }

        application.look()
        assertThat(list.openOrders).containsExactlyInAnyOrder("done", "rejected", "cancelled", "kept")
        val kept = list.taskOf("kept")

        list.assign(kept, "kermit")
        application.look()
        assertThat(list.tasks.getTaskInformation(kept).meta).containsEntry("assignee", "kermit")

        list.change(kept, mapOf("amount" to 7))
        application.look()
        assertThat(list.tasks.getPayload(kept)).isEqualTo(mapOf("order" to "kept", "amount" to 7))

        list.complete(list.taskOf("done"))
        list.reject(list.taskOf("rejected"))
        assertThat(list.openOrders).containsExactlyInAnyOrder("cancelled", "kept")

        engine.requests.cancel(instances.getValue("cancelled"))
        application.look()
        assertThat(list.openOrders).containsExactly("kept")

        application.look(3)
        assertThat(list.openOrders).containsExactly("kept")
        assertThat(engine.elementsOf(instances.getValue("done"))).contains("end")
        assertThat(engine.elementsOf(instances.getValue("rejected"))).contains("end-rejected")
      }
    }
  }

  @Test
  fun `a process that waits for a message reaches a user task, which is assigned to somebody else and completed`() {
    EngineUnderTest().use { engine ->
      val process = TestModel.bpmn("receive-task").with("bpmn:serviceTask", "bpmn:userTask")
      UserTaskApplication(engine.commands, "${process.id}-after").use { application ->
        val list = taskList(engine, application).also { it.open(process) }
        val instance = list.start(process, "4711").toLong()
        application.look()
        assertThat(list.openOrders).isEmpty()

        CorrelationApiImpl(engine.commands).correlateMessage(CorrelateMessageCmd(process.id, mapOf("paid" to true), Correlation.withKey("4711"))).within()
        application.look()
        val task = list.taskOf("4711")
        assertThat(list.tasks.getPayload(task)).isEqualTo(mapOf("order" to "4711", "paid" to true))

        listOf("kermit", "piggy").forEach {
          list.assign(task, it)
          application.look()
          assertThat(list.tasks.getTaskInformation(task).meta).containsEntry("assignee", it)
        }

        list.complete(task)
        assertThat(list.openOrders).isEmpty()
        assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
      }
    }
  }

  private fun taskList(engine: EngineUnderTest, application: UserTaskApplication) =
    TaskList(DeploymentApiImpl(engine.commands), StartProcessApiImpl(engine.commands), application.subscriptions, application.completion, application.modification)

  private fun EngineUnderTest.elementsOf(instance: Long) = client.history(instance).items.map { it.elementId }
}
