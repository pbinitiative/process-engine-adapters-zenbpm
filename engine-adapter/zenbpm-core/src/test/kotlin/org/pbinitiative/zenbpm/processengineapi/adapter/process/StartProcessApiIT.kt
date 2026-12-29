/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.process

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionAtElementCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.bundle
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class StartProcessApiIT {

  private val engine = EngineUnderTest()
  private val deployment: DeploymentApi = DeploymentApiImpl(engine.commands)
  private val api: StartProcessApi = StartProcessApiImpl(engine.commands)

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `a model is deployed and started through the API, and the returned ids are the keys of the engine`() {
    val process = TestModel.bpmn("service-task")

    val deployed = deployment.deploy(bundle(process)).get()
    val started = api.startProcess(StartProcessByDefinitionCmd(process.id)).get()

    val definition = json("/v1/process-definitions/${deployed.deploymentKey}")
    val instance = json("/v1/process-instances/${started.instanceId}")
    assertThat(definition["key"].asText()).isEqualTo(deployed.deploymentKey)
    assertThat(definition["bpmnProcessId"].asText()).isEqualTo(process.id)
    assertThat(instance["key"].asText()).isEqualTo(started.instanceId)
    assertThat(instance["processDefinitionKey"].asText()).isEqualTo(deployed.deploymentKey)
    assertThat(started.meta).isEqualTo(
      mapOf("processDefinitionId" to deployed.deploymentKey, "processDefinitionKey" to process.id, "processInstanceId" to started.instanceId)
    )
  }

  @Test
  fun `the instance has the payload as its variables, and the business key`() {
    val process = deployed("service-task")
    val payload = mapOf("order" to 1, "note" to null, "lines" to listOf(mapOf("sku" to "a")))

    val started = api.startProcess(StartProcessByDefinitionCmd(process.id, payload, mapOf(CommonRestrictions.BUSINESS_KEY to "${process.id}/1"))).get()

    val instance = instance(started)
    assertThat(instance?.variables).isEqualTo(payload)
    assertThat(instance?.businessKey).isEqualTo("${process.id}/1")
    assertThat(instance?.activeElementInstances?.map { it.elementId }).containsExactly("task")
  }

  @Test
  fun `the latest version is started`() {
    val process = deployed("service-task")
    val latest = deployment.deploy(bundle(process.with("Waits at a service task", "Still waits"))).get()

    val started = api.startProcess(StartProcessByDefinitionCmd(process.id)).get()

    assertThat(started.meta[CommonRestrictions.PROCESS_DEFINITION_ID]).isEqualTo(latest.deploymentKey)
  }

  @Test
  fun `a tenant changes nothing`() {
    val process = deployed("service-task")

    val with = api.startProcess(StartProcessByDefinitionCmd(process.id, mapOf("a" to 1), mapOf(CommonRestrictions.TENANT_ID to "tenant"))).get()
    val without = api.startProcess(StartProcessByDefinitionCmd(process.id, mapOf("a" to 1))).get()

    assertThat(with.meta.keys).isEqualTo(without.meta.keys)
    val instances = listOf(with, without).map { instance(it)!! }
    assertThat(instances).allMatch { it.state == ProcessInstanceState.ACTIVE && it.variables == mapOf("a" to 1) && it.businessKey == null }
    assertThat(instances.map { it.processDefinitionKey }.distinct()).hasSize(1)
  }

  @Test
  fun `a process the engine does not know fails the future`() {
    assertThatThrownBy { api.startProcess(StartProcessByDefinitionCmd("nobody-deployed-this")).get() }
      .cause()
      .isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(404) }
  }

  @Test
  fun `an instance whose first step fails is returned, and a warning names it`() {
    val process = deployed("calls-nobody")
    lateinit var started: ProcessInformation

    val log = logged { started = api.startProcess(StartProcessByDefinitionCmd(process.id)).get() }

    assertThat(instance(started)?.state).isEqualTo(ProcessInstanceState.FAILED)
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-102", started.instanceId, process.id)
    assertThat(engine.client.incidents(started.instanceId.toLong()).items).hasSize(1)
  }

  @Test
  fun `a start whose answer is lost has started one instance, and is not repeated`() {
    val process = deployed("service-task")

    relayed(Duration.ofSeconds(1)) { relay, behindRelay ->
      relay.swallowAnswers(true)

      assertThatThrownBy { StartProcessApiImpl(behindRelay.commands).startProcess(StartProcessByDefinitionCmd(process.id)).get(1, TimeUnit.MINUTES) }
        .cause()
        .isInstanceOf(ZenBpmException.OutcomeUnknown::class.java)
    }

    assertThat(instances(process)).hasSize(1)
  }

  @Test
  fun `a start that cannot be sent is repeated until the engine is there, and starts one instance`() {
    val process = deployed("service-task")

    relayed(Duration.ofSeconds(10)) { relay, behindRelay ->
      relay.cut()
      val future = StartProcessApiImpl(behindRelay.commands).startProcess(StartProcessByDefinitionCmd(process.id))
      assertThatThrownBy { future.get(500, TimeUnit.MILLISECONDS) }.isInstanceOf(TimeoutException::class.java)
      relay.restoreTo(address())

      val started = future.get(1, TimeUnit.MINUTES)

      assertThat(instances(process).map { "${it.key}" }).containsExactly(started.instanceId)
    }
  }

  @Test
  fun `a start at an element begins there, with the payload`() {
    val process = deployed("service-task")

    val started = api.startProcess(StartProcessByDefinitionAtElementCmd(process.id, "task", mapOf("order" to 1))).get()

    // It never entered the start event.
    assertThat(engine.client.history(started.instanceId.toLong()).items.map { it.elementId }).containsExactly("task")
    val instance = instance(started)
    assertThat(instance?.variables).isEqualTo(mapOf("order" to 1))
    assertThat(started.meta).isEqualTo(
      mapOf("processDefinitionId" to "${instance?.processDefinitionKey}", "processDefinitionKey" to process.id, "processInstanceId" to started.instanceId)
    )
  }

  @Test
  fun `a start at an element takes the latest version`() {
    val process = deployed("service-task")
    val first = api.startProcess(StartProcessByDefinitionAtElementCmd(process.id, "task")).get()
    val latest = deployment.deploy(bundle(process.with("Waits at a service task", "Still waits"))).get()

    val second = api.startProcess(StartProcessByDefinitionAtElementCmd(process.id, "task")).get()

    assertThat(listOf(first, second).map { instance(it)?.version }).containsExactly(1, 2)
    assertThat(second.meta[CommonRestrictions.PROCESS_DEFINITION_ID]).isEqualTo(latest.deploymentKey)
  }

  @Test
  fun `an element or a process the engine does not know fails the future`() {
    val process = deployed("service-task")

    assertThat(failureAtElement(process.id, "unknown").status).isEqualTo(500)
    assertThat(failureAtElement("${process.id}-unknown", "task")).hasMessageContaining("no process '${process.id}-unknown'")

    assertThat(instances(process)).isEmpty()
  }

  @Test
  fun `a business key is refused at an element`() {
    val process = deployed("service-task")
    val command = StartProcessByDefinitionAtElementCmd(process.id, "task", emptyMap(), mapOf(CommonRestrictions.BUSINESS_KEY to "42"))

    assertThatThrownBy { api.startProcess(command) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("business key")

    assertThat(instances(process)).isEmpty()
  }

  @Test
  fun `an element that fails at once fails the future, though there is an instance`() {
    val process = deployed("calls-nobody")

    val failure = failureAtElement(process.id, "call")

    assertThat(failure.status).isEqualTo(404)
    assertThat(failure).hasMessageContaining("An instance may exist all the same")
    assertThat(instances(process).map { it.state }).containsExactly(ProcessInstanceState.FAILED)
  }

  @Test
  fun `a gateway no flow leaves fails the future at an element, though there is an instance, and not by definition`() {
    val process = deployed("no-way-out")

    val failure = failureAtElement(process.id, "gateway")
    assertThat(failure.status).isEqualTo(500)
    assertThat(failure).hasMessageContaining("An instance may exist all the same")
    assertThat(instances(process).map { it.state }).containsExactly(ProcessInstanceState.FAILED)

    val started = api.startProcess(StartProcessByDefinitionCmd(process.id)).get()
    assertThat(instance(started)?.state).isEqualTo(ProcessInstanceState.FAILED)
  }

  @Test
  fun `a start that calls an archived process fails the future, though there is an instance`() {
    val called = archived()
    val process = TestModel.bpmn("calls-nobody").let { it.with("${it.id}-not-deployed", called.id) }
    deployment.deploy(bundle(process)).get()

    val failures = listOf(failureAtElement(process.id, "call"), failure(StartProcessByDefinitionCmd(process.id)))

    assertThat(failures).allSatisfy {
      assertThat(it.status).isEqualTo(409)
      assertThat(it).hasMessageContaining("An instance may exist all the same")
    }
    assertThat(instances(process).map { it.state }).containsExactly(ProcessInstanceState.FAILED, ProcessInstanceState.FAILED)
  }

  @Test
  fun `an archived process is refused with the same status, and there is no instance`() {
    val process = archived()

    assertThat(failureAtElement(process.id, "task").status).isEqualTo(409)
    assertThat(failure(StartProcessByDefinitionCmd(process.id)).status).isEqualTo(409)

    assertThat(instances(process)).isEmpty()
  }

  private fun archived(): TestModel = TestModel.bpmn("service-task").also {
    val definition = deployment.deploy(bundle(it)).get().deploymentKey
    assertThat(engine.requests.post("/v1/process-definitions/$definition/archive", "").statusCode()).isEqualTo(204)
  }

  private fun failureAtElement(bpmnProcessId: String, elementId: String) = failure(StartProcessByDefinitionAtElementCmd(bpmnProcessId, elementId))

  private fun failure(command: StartProcessCommand): ZenBpmException.Permanent {
    val future = api.startProcess(command)
    assertThatThrownBy { future.get(1, TimeUnit.MINUTES) }.cause().isInstanceOf(ZenBpmException.Permanent::class.java)
    return future.exceptionNow() as ZenBpmException.Permanent
  }

  private fun deployed(model: String): TestModel = TestModel.bpmn(model).also { deployment.deploy(bundle(it)).get() }

  private fun instance(information: ProcessInformation): ProcessInstanceRef? = engine.client.instance(information.instanceId.toLong())

  private fun instances(process: TestModel): List<ProcessInstanceRef> = engine.client.instances(InstanceFilter(bpmnProcessId = process.id)).items

  private fun json(path: String): JsonNode = ObjectMapper().readTree(engine.requests.get(path).body())

  private fun address() = ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")

  private fun relayed(requestTimeout: Duration, test: (TcpRelay, EngineUnderTest) -> Unit) = TcpRelay.to(address()).use { relay ->
    EngineUnderTest("http://${relay.address}", requestTimeout).use { test(relay, it) }
  }
}
