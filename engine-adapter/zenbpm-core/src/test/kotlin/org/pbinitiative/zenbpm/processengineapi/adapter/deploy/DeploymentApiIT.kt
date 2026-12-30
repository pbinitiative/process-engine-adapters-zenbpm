/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.bundle
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageOutcome
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessDefinitionRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.resource
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.pbinitiative.zenbpm.processengineapi.adapter.waitsWithoutKey
import java.time.Duration
import java.util.concurrent.TimeUnit

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class DeploymentApiIT {

  private val engine = EngineUnderTest()
  private val api = DeploymentApiImpl(engine.commands)

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `a deployed model is in the engine under the returned key`() {
    val process = TestModel.bpmn("service-task")

    val information = api.deploy(bundle(process)).get()

    val definition = engine.requests.get("/v1/process-definitions/${information.deploymentKey}")
    assertThat(definition.statusCode()).isEqualTo(200)
    assertThat(definition.body()).contains(""""bpmnProcessId":"${process.id}"""")
    assertThat(information.deploymentTime).isNull()
  }

  @Test
  fun `a bundle has the keys of its processes in their order`() {
    val processes = List(3) { TestModel.bpmn("service-task") }

    val keys = api.deploy(bundle(*processes.toTypedArray())).get().deploymentKey.split(",")

    assertThat(keys).isEqualTo(processes.map { "${versions(it).single().key}" })
  }

  @Test
  fun `the same resource again has the same key`() {
    val process = TestModel.bpmn("service-task")

    val first = api.deploy(bundle(process)).get()

    assertThat(api.deploy(bundle(process)).get()).isEqualTo(first)
    assertThat(versions(process)).hasSize(1)
  }

  @Test
  fun `a bundle that fails in the middle leaves the resources before it deployed`() {
    val first = TestModel.bpmn("service-task")
    val last = TestModel.bpmn("service-task")
    val command = DeployBundleCommand(listOf(first.resource(), TestModel.bpmn("service-task").with("targetRef=\"task\"", "targetRef=\"nowhere\"").resource("broken.bpmn"), last.resource()))

    assertThatThrownBy { api.deploy(command).get() }
      .cause()
      .isInstanceOf(ZenBpmException.Permanent::class.java)
      .hasMessageContainingAll("400", "'broken.bpmn' was not deployed. Deployed before it: '${first.id}.bpmn'.")

    assertThat(versions(first)).hasSize(1)
    assertThat(versions(last)).isEmpty()
  }

  @Test
  fun `a tenant changes nothing`() {
    val process = TestModel.bpmn("service-task")

    val withTenant = api.deploy(bundle(process).copy(tenantId = "tenant")).get()

    assertThat(withTenant.tenantId).isNull()
    assertThat(api.deploy(bundle(process)).get()).isEqualTo(withTenant)
  }

  @Test
  fun `an older version that is deployed again becomes the latest one`() {
    val older = TestModel.bpmn("service-task")
    val newer = older.with("Waits at a service task", "Still waits")

    val keys = listOf(older, newer, older).map { api.deploy(bundle(it)).get().deploymentKey }

    assertThat(keys).doesNotHaveDuplicates()
    assertThat(versions(older).map { it.version to "${it.key}" }).containsExactly(1 to keys[0], 2 to keys[1], 3 to keys[2])
  }

  @Test
  fun `an older version with a version tag that is deployed again keeps its key and its place`() {
    fun TestModel.tagged(tag: String) = with(
      "isExecutable=\"true\">",
      "isExecutable=\"true\"><bpmn:extensionElements><zenbpm:versionTag value=\"$tag\"/></bpmn:extensionElements>",
    )

    val process = TestModel.bpmn("service-task")
    val older = process.tagged("1.0")
    val newer = process.with("Waits at a service task", "Still waits").tagged("1.1")

    val keys = listOf(older, newer, older).map { api.deploy(bundle(it)).get().deploymentKey }

    assertThat(keys[2]).isEqualTo(keys[0])
    assertThat(versions(process).map { it.version to "${it.key}" }).containsExactly(1 to keys[0], 2 to keys[1])
  }

  /** What the refusal of such a file is for. */
  @Test
  fun `the engine runs the elements of all processes of a file as the last one`() {
    val pools = TestModel.bpmn("two-pools")

    assertThat(engine.requests.deploy("/v1/process-definitions", pools).statusCode()).isEqualTo(201)

    assertThat(engine.client.processDefinitions("${pools.id}-customer").items).isEmpty()
    assertThat(engine.client.startInstance("${pools.id}-supplier").activeElementInstances?.map { it.elementId })
      .containsExactlyInAnyOrder("customer-task", "supplier-task")
  }

  /** Why the adapter refuses it and does not leave that to the engine. */
  @ParameterizedTest
  @ValueSource(strings = ["\n<?xml", "<?xml"])
  fun `the engine takes a file that is not well-formed, with all its processes, and the adapter does not`(start: String) {
    val pools = TestModel.bpmn("two-pools")
    val malformed = if (start == "<?xml") pools.with("</bpmn:definitions>", "</bpmn:definitions>behind the root") else pools.with("<?xml", start)

    assertThatThrownBy { api.deploy(bundle(malformed)) }.isInstanceOf(IllegalArgumentException::class.java)
    assertThat(engine.requests.deploy("/v1/process-definitions", malformed).statusCode()).isEqualTo(201)

    assertThat(engine.client.startInstance("${pools.id}-supplier").activeElementInstances).hasSize(2)
  }

  @Test
  fun `a file with an empty pool in front of its process runs that process, which has the name of the pool if it has none`() {
    val named = TestModel.bpmn("service-task")
    val unnamed = TestModel.bpmn("service-task")
    val partner = "<bpmn:process id=\"partner\" name=\"Partner\" isExecutable=\"false\"/><bpmn:process "

    api.deploy(bundle(named.with("<bpmn:process ", partner), unnamed.with(" name=\"Waits at a service task\"", "").with("<bpmn:process ", partner))).get()

    assertThat(engine.client.startInstance(named.id).activeElementInstances?.map { it.elementId }).containsExactly("task")
    assertThat(listed(named)).contains(""""bpmnProcessName":"Waits at a service task"""")
    assertThat(listed(unnamed)).contains(""""bpmnProcessName":"Partner"""")
  }

  @Test
  fun `the engine gives a process without an id the one of an empty pool in front of it, and the adapter refuses it`() {
    val process = TestModel.bpmn("service-task")
    val withoutId = process.with("<bpmn:process id=\"${process.id}\"", "<bpmn:process id=\"${process.id}-partner\"/><bpmn:process")

    assertThatThrownBy { api.deploy(bundle(withoutId)) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no id")
    assertThat(engine.requests.deploy("/v1/process-definitions", withoutId).statusCode()).isEqualTo(201)

    assertThat(engine.client.startInstance("${process.id}-partner").activeElementInstances?.map { it.elementId }).containsExactly("task")
  }

  /** The definition is there and can be started, but its message does not reach it as long as the first one begins with it. Camunda 8 would start an instance of each. */
  @Test
  fun `a second process that begins with the same message is stored and answered 500, and the message starts the first one alone`() {
    val first = TestModel.bpmn("started-by-message")
    val second = TestModel.bpmn("started-by-message").let { it.with("name=\"${it.id}\"", "name=\"${first.id}\"") }
    api.deploy(bundle(first)).get()

    // Deploying it once more does not help while the name is taken.
    repeat(2) { assertStoredAndRefused(second) }
    val started = List(3) { engine.client.publishMessage(first.id) }

    assertThat(versions(second)).hasSize(1)
    assertThat(started).allMatch { it.outcome == MessageOutcome.STARTED }
    assertThat(engine.instances(first).map { it.key }).containsExactlyInAnyOrderElementsOf(started.map { it.processInstanceKey })
    assertThat(engine.instances(second)).isEmpty()
    assertThat(engine.client.startInstance(second.id).state).isEqualTo(ProcessInstanceState.ACTIVE)
  }

  @Test
  fun `a process that begins with a message an instance waits for without a key is stored and answered 500, and begins with it once it is deployed again behind that instance`() {
    val waiting = waitsWithoutKey()
    api.deploy(bundle(waiting)).get()
    val instance = engine.client.startInstance(waiting.id)
    val process = TestModel.bpmn("started-by-message").let { it.with("name=\"${it.id}\"", "name=\"${waiting.id}\"") }

    assertStoredAndRefused(process)
    assertThat(engine.client.publishMessage(waiting.id)).isEqualTo(MessageResult(instance.key, MessageOutcome.CORRELATED))
    // The name is free now, but nobody has told the engine again who begins with it.
    assertThatThrownBy { engine.client.publishMessage(waiting.id) }.isInstanceOf(ZenBpmException.NotWaiting::class.java)
    api.deploy(bundle(process)).get()
    val started = engine.client.publishMessage(waiting.id)

    assertThat(versions(process)).hasSize(1)
    assertThat(started.outcome).isEqualTo(MessageOutcome.STARTED)
    assertThat(engine.instances(process).map { it.key }).containsExactly(started.processInstanceKey)
  }

  private fun assertStoredAndRefused(process: TestModel) {
    assertThatThrownBy { api.deploy(bundle(process)).get() }
      .cause()
      .isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(500) }
      .hasMessageContaining("'${process.id}.bpmn' may be deployed all the same")
    assertThat(versions(process)).hasSize(1)
  }

  @Test
  fun `a deployment whose answer is lost is repeated, and there is one version`() {
    TcpRelay.to(ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")).use { relay ->
      EngineUnderTest("http://${relay.address}", requestTimeout = Duration.ofSeconds(1)).use { behindRelay ->
        val process = TestModel.bpmn("service-task")
        relay.swallowAnswers(true)

        val future = DeploymentApiImpl(behindRelay.commands).deploy(bundle(process))
        val deployed = engine.commands.execute(bundle(process), { }) { readUntil(Duration.ofSeconds(10), { processDefinitions(process.id).items }) { it.isNotEmpty() } }
        assertThat(deployed.get()).hasSize(1)
        assertThat(future).isNotDone()
        relay.swallowAnswers(false)

        assertThat(future.get(1, TimeUnit.MINUTES).deploymentKey).isEqualTo("${versions(process).single().key}")
      }
    }
  }

  private fun listed(process: TestModel): String = engine.requests.get("/v1/process-definitions?bpmnProcessId=${process.id}").body()

  private fun versions(process: TestModel): List<ProcessDefinitionRef> = engine.client.processDefinitions(process.id).items
}
