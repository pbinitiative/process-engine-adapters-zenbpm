/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.bundle
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.process.StartProcessApiImpl

/** A process from its deployment to its end, as an application runs it: it knows the interfaces of the Process Engine API and nothing else. */
internal class ServiceTaskProcessIT {

  /** The part of the application. */
  private class Shop(
    private val deployment: DeploymentApi,
    private val start: StartProcessApi,
    private val subscriptions: TaskSubscriptionApi,
    private val completion: ServiceTaskCompletionApi,
  ) {
    val ended = Tasks()

    fun run(process: TestModel): String {
      deployment.deploy(bundle(process)).get()
      subscribe("${process.id}-charge", Tasks { completion.completeTask(CompleteTaskCmd(it.taskId, mapOf("receipt" to it.payload["order"]))).get() })
      subscribe("${process.id}-ship", Tasks { completion.completeTaskByError(CompleteTaskByErrorCmd(it.taskId, "mapped", "out of stock", mapOf("missing" to it.payload["receipt"]))).get() })
      return start.startProcess(StartProcessByDefinitionCmd(process.id, mapOf("order" to 4711))).get().instanceId
    }

    private fun subscribe(jobType: String, tasks: Tasks) =
      subscriptions.subscribeForTask(SubscribeForTaskCmd(emptyMap(), TaskType.EXTERNAL, jobType, null, tasks, ended.terminations)).get()
  }

  @Test
  fun `a process with two service tasks is deployed and started, the first is completed, and the second ends with an error that is caught`() {
    EngineUnderTest().use { engine ->
      ApplicationUnderTest(engine).use { application ->
        application.start()
        val shop = Shop(DeploymentApiImpl(engine.commands), StartProcessApiImpl(engine.commands), application.subscriptions, application.completion)

        val instance = shop.run(TestModel.bpmn("two-tasks")).toLong()
        shop.ended.awaitEnd(2)

        assertThat(engine.client.history(instance).items.map { it.elementId }).contains("charge", "ship", "out-of-stock").doesNotContain("shipped")
        assertThat(engine.client.instance(instance)?.variables).isEqualTo(mapOf("order" to 4711, "receipt" to 4711, "missing" to 4711))
      }
    }
  }
}
