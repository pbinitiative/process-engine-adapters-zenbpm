/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.deploy.NamedResource
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskExecutionCleanup
import dev.bpmcrafters.processengineapi.task.TaskExecutionObserver
import dev.bpmcrafters.processengineapi.task.TaskExecutionOutcome
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.task.RefreshableDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.SubscribingServiceTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.springframework.context.ApplicationContext
import org.springframework.core.annotation.Order
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** The observers of an application, on the engine. The test starts the deliveries by hand, since no lifecycle begins in such a context. */
class TaskObserversIT {

  private val engine = ZenBpmEngineContainer.shared()
  private val told = CopyOnWriteArrayList<String>()

  private open inner class Recording(private val name: String) : TaskExecutionObserver {

    override fun onStart(task: TaskInformation, taskType: TaskType): TaskExecutionCleanup {
      told += "$name start $taskType ${task.taskId}"
      return TaskExecutionCleanup.NONE
    }

    override fun onOutcome(taskId: String, taskType: TaskType, outcome: TaskExecutionOutcome) {
      told += "$name outcome $taskType $taskId ${outcome.javaClass.simpleName}"
    }

    override fun onTermination(task: TaskInformation, taskType: TaskType) {
      told += "$name termination $taskType ${task.taskId} ${task.meta[TaskInformation.REASON]}"
    }
  }

  @Order(1)
  private inner class First : Recording("first")

  @Order(2)
  private inner class Second : Recording("second")

  private fun withStarter(jobType: String, test: ApplicationContext.() -> Unit) = starterContext(
    "engine.rest-address=${engine.restAddress}", "engine.grpc-address=${engine.grpcAddress}", "user-tasks.job-types=$jobType",
  ).withBean(Second::class.java, { Second() }).withBean(First::class.java, { First() }).run {
    assertThat(it).hasNotFailed()
    it.test()
  }

  @Test
  fun `they are told of a service task, its completion and its end`() {
    val model = TestModel.bpmn("service-task")
    withStarter("none-${model.id}") {
      start(model)
      val completion = getBean(ServiceTaskCompletionApi::class.java)
      subscribe(TaskType.EXTERNAL, model.id) { completion.completeTask(CompleteTaskCmd(it.taskId, emptyMap())).get(30, TimeUnit.SECONDS) }
      getBean(SubscribingServiceTaskDelivery::class.java).start()

      eventually { told.size == 6 }
      val task = told.first().substringAfterLast(' ')
      assertThat(told).containsExactlyInAnyOrderElementsOf(
        listOf("first", "second").flatMap { listOf("$it start EXTERNAL $task", "$it outcome EXTERNAL $task Completed", "$it termination EXTERNAL $task complete") }
      )
      assertThat(told.filter { "start" in it }).containsExactly("first start EXTERNAL $task", "second start EXTERNAL $task")
    }
  }

  @Test
  fun `they are told of user tasks, one that is completed and one that is cancelled`() {
    val model = TestModel.bpmn("user-task")
    withStarter(model.id) {
      start(model)
      val cancelled = start(model)
      val tasks = CopyOnWriteArrayList<TaskInformation>()
      subscribe(TaskType.USER, null) { tasks += it }
      val delivery = getBean(RefreshableDelivery::class.java)
      delivery.refresh()
      assertThat(tasks).hasSize(2)
      val (toCancel, toComplete) = tasks.partition { it.meta["processInstanceId"] == cancelled }.let { (a, b) -> a.single().taskId to b.single().taskId }

      getBean(UserTaskCompletionApi::class.java).completeTask(CompleteTaskCmd(toComplete, emptyMap())).get(30, TimeUnit.SECONDS)
      EngineRequests(engine.restAddress).cancel(cancelled.toLong())
      eventually { delivery.refresh(); told.count { "termination" in it } == 4 }

      for (observer in listOf("first", "second")) {
        assertThat(told).contains(
          "$observer start USER $toComplete", "$observer outcome USER $toComplete Completed", "$observer termination USER $toComplete complete",
          "$observer start USER $toCancel", "$observer termination USER $toCancel delete",
        )
      }
    }
  }

  private fun ApplicationContext.start(model: TestModel): String {
    getBean(DeploymentApi::class.java).deploy(DeployBundleCommand(listOf(NamedResource("${model.id}.bpmn", model.content.inputStream())))).get(30, TimeUnit.SECONDS)
    return getBean(StartProcessApi::class.java).startProcess(StartProcessByDefinitionCmd(model.id)).get(30, TimeUnit.SECONDS).instanceId
  }

  private fun ApplicationContext.subscribe(type: TaskType, description: String?, handler: (TaskInformation) -> Unit) {
    getBean(TaskSubscriptionApi::class.java).subscribeForTask(SubscribeForTaskCmd(emptyMap(), type, description, null, { task, _ -> handler(task) }, { })).get()
  }
}
