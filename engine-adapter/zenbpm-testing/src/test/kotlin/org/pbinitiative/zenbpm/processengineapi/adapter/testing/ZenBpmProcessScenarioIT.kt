/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer
import dev.bpmcrafters.processengineapi.testing.jgiven.ActionStage
import dev.bpmcrafters.processengineapi.testing.jgiven.AssertStage
import dev.bpmcrafters.processengineapi.testing.jgiven.ProcessScenarioTest
import dev.bpmcrafters.processengineapi.testing.jgiven.given
import dev.bpmcrafters.processengineapi.testing.jgiven.then
import dev.bpmcrafters.processengineapi.testing.jgiven.whenever
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.time.Duration

/** What an application writes: a process test in the language of `process-engine-api-testing`, where only the qualifier names the engine. */
@UseProcessTestInitializer(qualifier = "zenbpm")
internal class ZenBpmProcessScenarioIT : ProcessScenarioTest<ShopActionStage, ShopAssertStage>() {

  private val process = TestModel.bpmn("service-task")

  @Test
  fun `a process is deployed and started, its worker completes the task, and it ends`() {
    given {
      processIsDeployed(bundle(process))
      workerCompletes(process.id, "result" to "charged")
    }
    whenever {
      processIsStartedByDefinition(process.id)
    }
    then {
      processIsFinished()
    }
  }

  @Test
  fun `an external task that fails until no retry is left has an incident`() {
    given {
      processIsDeployed(bundle(process))
    }
    whenever {
      processIsStartedByDefinition(process.id)
      repeat(3) { attempt ->
        externalTaskIsSelected(process.id)
        externalTaskHasFailed("no money", retries = 2 - attempt)
      }
    }
    then {
      processHasIncidents(emptyMap())
      processHasNotPassed("end")
    }
  }

  private val exits = TestModel.bpmn("user-task-exits").let {
    it.with("<bpmn:messageEventDefinition id=\"message-definition\" messageRef=\"message\"/>", "<bpmn:timerEventDefinition id=\"message-definition\"><bpmn:timeDuration>PT1M</bpmn:timeDuration></bpmn:timerEventDefinition>")
  }

  @Test
  fun `a user task nobody completes is left when its time is over`() {
    given {
      processIsDeployed(bundle(exits))
      processIsStartedByDefinition(exits.id)
      processWaitsInUserTask("task")
    }
    whenever {
      timePasses(Duration.ofSeconds(61))
    }
    then {
      processIsFinished()
      processHasPassedInOrder("start", "task", "withdrawn", "end-withdrawn")
      processHasNotPassed("end")
    }
  }

  @Test
  fun `a user task is changed, read back and left with an error`() {
    given {
      processIsDeployed(bundle(exits))
      processIsStartedByDefinition(exits.id, mapOf("amount" to 1))
      processWaitsInUserTask("task")
    }
    whenever {
      selectedUserTaskPayloadIsUpdated(mapOf("amount" to 2))
      taskHasPayload("amount" to 2)
      userTaskIsRejected("rejected")
    }
    then {
      processIsFinished()
      processHasPassed("caught-rejected", "end-rejected")
    }
  }
}

internal open class ShopActionStage : ActionStage<ShopActionStage>() {

  open fun workerCompletes(jobType: String, vararg payload: Pair<String, Any?>): ShopActionStage = step {
    val completion = runtimeApis().serviceTaskCompletionApi()
    runtimeApis().taskSubscriptionApi().subscribeForTask(
      SubscribeForTaskCmd(emptyMap(), TaskType.EXTERNAL, jobType, null, { task, _ -> completion.completeTask(CompleteTaskCmd(task.taskId, mapOf(*payload))).get() }, { })
    ).get()
  }

  open fun taskHasPayload(vararg payload: Pair<String, Any?>): ShopActionStage = step {
    assertThat(payloadApi().getTaskPayload(taskInformation.taskId)).contains(*payload.map { (name, value) -> entry(name, value) }.toTypedArray())
  }

  open fun userTaskIsRejected(errorCode: String): ShopActionStage = step {
    runtimeApis().userTaskCompletionApi().completeTaskByError(CompleteTaskByErrorCmd(taskInformation.taskId, errorCode, null, emptyMap())).get()
  }
}

internal open class ShopAssertStage : AssertStage<ShopAssertStage>()
