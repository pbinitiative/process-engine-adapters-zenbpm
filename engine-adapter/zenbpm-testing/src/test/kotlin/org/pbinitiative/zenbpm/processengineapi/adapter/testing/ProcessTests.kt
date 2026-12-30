/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import dev.bpmcrafters.processengineapi.deploy.NamedResource
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskHandler
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import dev.bpmcrafters.processengineapi.testing.bootstrap.ProcessTestInitializationRequest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant

/** The engine the tests of this module share, seen past the module. */
internal object SharedEngine {
  private val container get() = ZenBpmEngineContainer.shared()
  val client by lazy { ZenBpmRestClient(ZenBpmClientConfiguration(container.restAddress, container.grpcAddress, "testing-it")) }
  val requests by lazy { EngineRequests(container.restAddress) }

  fun state(instanceId: String): ProcessInstanceState? = client.instance(instanceId.toLong())?.state
}

/** A context as a test class with these [settings] gets it, closed after [test]. */
internal fun <T> processTest(vararg settings: Pair<String, String>, test: ProcessTestContext.() -> T): T = context(*settings).use { it.test() }

internal fun context(vararg settings: Pair<String, String>): ProcessTestContext =
  ZenBpmProcessTestInitializer().initialize(ProcessTestInitializationRequest(SharedEngine::class.java, mapOf(*settings)))

internal fun ProcessTestContext.deployed(name: String): TestModel = TestModel.bpmn(name).also(::deploy)

internal fun ProcessTestContext.deploy(model: TestModel) {
  runtime().deploymentApi().deploy(bundle(model)).get()
}

internal fun bundle(model: TestModel) = DeployBundleCommand(listOf(NamedResource("${model.id}.bpmn", model.content.inputStream())))

/** @return the id of the instance */
internal fun ProcessTestContext.start(model: TestModel, vararg payload: Pair<String, Any?>): String =
  runtime().startProcessApi().startProcess(StartProcessByDefinitionCmd(model.id, mapOf(*payload))).get().instanceId

internal fun ProcessTestContext.subscribe(type: TaskType, key: String?, restrictions: Map<String, String> = emptyMap(), handler: (TaskInformation, Map<String, Any?>) -> Unit) {
  runtime().taskSubscriptionApi().subscribeForTask(SubscribeForTaskCmd(restrictions, type, key, null, TaskHandler(handler)) { }).get()
}

internal fun ProcessTestContext.complete(task: TaskInformation, vararg payload: Pair<String, Any?>) {
  runtime().serviceTaskCompletionApi().completeTask(CompleteTaskCmd(task.taskId, mapOf(*payload))).get()
}

internal fun ProcessTestContext.start(name: String, vararg payload: Pair<String, Any?>): String = start(deployed(name), *payload)

/** A process whose two branches wait at a task each: one in a sub-process, and one in a process it calls, which is [called]. */
internal fun ProcessTestContext.startWithChildren(called: TestModel): String = start(TestModel.bpmn("has-child-processes").with("called-process", called.id).also(::deploy))

/** The id of the process instance a task belongs to. */
internal val TaskInformation.instance: String? get() = meta[CommonRestrictions.PROCESS_INSTANCE_ID]

/** An assertion that fails should not take the time one has that holds late. */
internal val SOON = "zenbpm.timeout" to "PT0.5S"

/** Waits past the module, with a deadline far above what is expected. */
internal fun eventually(within: Duration = Duration.ofSeconds(60), condition: () -> Boolean) {
  val deadline = Instant.now() + within
  while (!condition()) {
    check(Instant.now() < deadline) { "That did not come true within $within." }
    Thread.sleep(20)
  }
}
