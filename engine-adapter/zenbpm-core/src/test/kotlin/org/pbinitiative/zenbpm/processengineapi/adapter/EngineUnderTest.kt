/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter

import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import dev.bpmcrafters.processengineapi.deploy.NamedResource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.task.eventually
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.util.concurrent.Executors

/**
 * The shared engine, and the commands of the adapter on it.
 *
 * @param address where the commands find the engine, for a test with a relay in between
 */
internal class EngineUnderTest(
  address: String = ZenBpmEngineContainer.shared().restAddress,
  requestTimeout: Duration = Duration.ofSeconds(10),
) : AutoCloseable {

  private val engine = ZenBpmEngineContainer.shared()
  private val executor = Executors.newVirtualThreadPerTaskExecutor()

  /** The client the commands use. A test may ask with it as well. */
  val client = ZenBpmRestClient(ZenBpmClientConfiguration(address, engine.grpcAddress, "core-it", requestTimeout = requestTimeout))

  val commands = EngineCommands(client, ZenBpmCommandRetry(), executor)

  /** The engine without the adapter, and without a relay. */
  val requests = EngineRequests(engine.restAddress)

  /** The instances of a [process], in no order a test may count on. */
  fun instances(process: TestModel): List<ProcessInstanceRef> = client.instances(InstanceFilter(bpmnProcessId = process.id)).items

  /** Waits for the jobs of a [process] that a sub-process, a multi-instance element or a branch beside another one makes after the start was answered. */
  fun awaitJobs(process: TestModel, number: Int = 1) = eventually { client.jobs(JobFilter(process.id)).items.size == number }

  /** Resolves what keeps an instance from going on. */
  fun resolveIncidents(processInstanceKey: Long) {
    val open = client.incidents(processInstanceKey).items.filter { it.resolvedAt == null }
    check(open.isNotEmpty()) { "The instance $processInstanceKey has no open incident." }
    open.forEach { requests.resolve(it.key) }
  }

  override fun close() {
    executor.shutdownNow()
    client.close()
  }
}

internal fun TestModel.resource(name: String = "$id.bpmn") = NamedResource(name, content.inputStream())

internal fun bundle(vararg models: TestModel) = DeployBundleCommand(models.map { it.resource() })

/** A process whose instances wait for a message by its name alone. The message has the id of the model for its name. */
internal fun waitsWithoutKey() = TestModel.bpmn("waits-for-message").with("<zenbpm:subscription correlationKey=\"=order\"/>", "")
