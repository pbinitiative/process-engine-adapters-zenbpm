/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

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
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel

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
}

internal open class ShopActionStage : ActionStage<ShopActionStage>() {

  open fun workerCompletes(jobType: String, vararg payload: Pair<String, Any?>): ShopActionStage = step {
    val completion = runtimeApis().serviceTaskCompletionApi()
    runtimeApis().taskSubscriptionApi().subscribeForTask(
      SubscribeForTaskCmd(emptyMap(), TaskType.EXTERNAL, jobType, null, { task, _ -> completion.completeTask(CompleteTaskCmd(task.taskId, mapOf(*payload))).get() }, { })
    ).get()
  }
}

internal open class ShopAssertStage : AssertStage<ShopAssertStage>()
