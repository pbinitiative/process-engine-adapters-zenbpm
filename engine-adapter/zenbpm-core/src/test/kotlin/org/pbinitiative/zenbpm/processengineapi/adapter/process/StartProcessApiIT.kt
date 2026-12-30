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
import dev.bpmcrafters.processengineapi.process.StartProcessByMessageCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.bundle
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ApplicationUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.task.Tasks
import org.pbinitiative.zenbpm.processengineapi.adapter.task.eventually
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.pbinitiative.zenbpm.processengineapi.adapter.waitsWithoutKey
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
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

    assertThat(engine.instances(process)).hasSize(1)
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

      assertThat(engine.instances(process).map { "${it.key}" }).containsExactly(started.instanceId)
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

    assertThat(engine.instances(process)).isEmpty()
  }

  @Test
  fun `a business key is refused at an element`() {
    val process = deployed("service-task")
    val command = StartProcessByDefinitionAtElementCmd(process.id, "task", emptyMap(), mapOf(CommonRestrictions.BUSINESS_KEY to "42"))

    assertThatThrownBy { api.startProcess(command) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("business key")

    assertThat(engine.instances(process)).isEmpty()
  }

  @Test
  fun `an element that fails at once fails the future, though there is an instance`() {
    val process = deployed("calls-nobody")

    val failure = failureAtElement(process.id, "call")

    assertThat(failure.status).isEqualTo(404)
    assertThat(failure).hasMessageContaining("An instance may exist all the same")
    assertThat(engine.instances(process).map { it.state }).containsExactly(ProcessInstanceState.FAILED)
  }

  @Test
  fun `a gateway no flow leaves fails the future at an element, though there is an instance, and not by definition`() {
    val process = deployed("no-way-out")

    val failure = failureAtElement(process.id, "gateway")
    assertThat(failure.status).isEqualTo(500)
    assertThat(failure).hasMessageContaining("An instance may exist all the same")
    assertThat(engine.instances(process).map { it.state }).containsExactly(ProcessInstanceState.FAILED)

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
    assertThat(engine.instances(process).map { it.state }).containsExactly(ProcessInstanceState.FAILED, ProcessInstanceState.FAILED)
  }

  @Test
  fun `an archived process is refused with the same status, and there is no instance`() {
    val process = archived()

    assertThat(failureAtElement(process.id, "task").status).isEqualTo(409)
    assertThat(failure(StartProcessByDefinitionCmd(process.id)).status).isEqualTo(409)

    assertThat(engine.instances(process)).isEmpty()
  }

  @Test
  fun `a message starts an instance of the process that begins with it`() {
    val process = deployed("started-by-message")

    val started = api.startProcess(StartProcessByMessageCmd(process.id, mapOf("order" to 1))).get(1, TimeUnit.MINUTES)

    assertThat(engine.instances(process).map { "${it.key}" }).containsExactly(started.instanceId)
    assertThat(instance(started)?.activeElementInstances?.map { it.elementId }).containsExactly("task")
    assertThat(started.meta).isEqualTo(mapOf("processInstanceId" to started.instanceId))
  }

  @Test
  fun `a message no process begins with fails the future`() {
    val process = deployed("waits-for-message")

    val failure = messageFailure(StartProcessByMessageCmd(process.id))

    assertThat(failure).isInstanceOf(ZenBpmException.NotWaiting::class.java).hasMessageContaining("The message '${process.id}' may have had an effect all the same")
    assertThat(engine.instances(process)).isEmpty()
  }

  @Test
  fun `a business key is refused at a start by message`() {
    val process = deployed("started-by-message")
    val command = StartProcessByMessageCmd(process.id, emptyMap(), mapOf(CommonRestrictions.BUSINESS_KEY to "42"))

    assertThatThrownBy { api.startProcess(command) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("business key")

    assertThat(engine.instances(process)).isEmpty()
  }

  /** The names of a process and a tenant change nothing: whoever begins with the message is started. */
  @Test
  fun `a start by message starts the process with the message, whatever process the restriction names`() {
    val process = deployed("started-by-message")
    val another = deployed("service-task")
    val restrictions = mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to another.id, CommonRestrictions.TENANT_ID to "tenant")

    api.startProcess(StartProcessByMessageCmd(process.id, emptyMap(), restrictions)).get(1, TimeUnit.MINUTES)

    assertThat(engine.instances(process)).hasSize(1)
    assertThat(engine.instances(another)).isEmpty()
  }

  @Test
  fun `a process that begins with a receive task has one instance at a time, and further messages fail the future until it has ended`() {
    val process = deployed("begins-with-receive-task")
    val command = StartProcessByMessageCmd(process.id)

    val first = api.startProcess(command).get(1, TimeUnit.MINUTES)
    val failure = messageFailure(command)
    engine.requests.cancel(first.instanceId.toLong())
    val second = api.startProcess(command).get(1, TimeUnit.MINUTES)

    assertThat(failure).isInstanceOf(ZenBpmException.NotWaiting::class.java)
    assertThat(engine.instances(process).map { "${it.key}" }).containsExactlyInAnyOrder(first.instanceId, second.instanceId)
  }

  @ParameterizedTest
  @CsvSource("call,404", "nowhere,500")
  fun `an instance a message starts and whose first step fails fails the future, though it exists`(way: String, status: Int) {
    val process = deployed("fails-after-start")

    val failure = messageFailure(StartProcessByMessageCmd(process.id, mapOf("way" to way)))

    assertThat(failure.status).isEqualTo(status)
    assertThat(failure).hasMessageContaining("may have had an effect all the same")
    assertThat(engine.instances(process).map { it.state }).containsExactly(ProcessInstanceState.FAILED)
  }

  /** v1.11.0 of the engine answered some of them with 201 and started nothing. */
  @Test
  fun `fifty starts of one message at the same moment start fifty instances`() {
    val process = deployed("started-by-message")

    val starts = simultaneously(50) { api.startProcess(StartProcessByMessageCmd(process.id, mapOf("order" to it))).get(1, TimeUnit.MINUTES) }

    assertThat(starts).allMatch { it.isSuccess }
    assertThat(engine.instances(process).map { it.variables }).containsExactlyInAnyOrderElementsOf(List(50) { mapOf("order" to it) })
  }

  @Test
  fun `each of fifty starts returns its own instance, which is the one its first task names`() {
    val process = deployed("started-by-message")
    val tasks = Tasks()
    ApplicationUnderTest(engine).use { application ->
      application.subscribe(process.id, tasks)
      application.start()

      val starts = simultaneously(50) { it to api.startProcess(StartProcessByMessageCmd(process.id, mapOf("order" to it))).get(1, TimeUnit.MINUTES).instanceId }
      eventually { tasks.all.size == 50 }

      assertThat(tasks.all.map { it.payload["order"] to it.instance }).containsExactlyInAnyOrderElementsOf(starts.map { it.getOrThrow() })
    }
  }

  @Test
  fun `an instance a message starts has the payload of the command and no other variable`() {
    val process = deployed("started-by-message")
    val payload = mapOf("order" to 1, "note" to null, "lines" to listOf(mapOf("sku" to "a")))

    val started = api.startProcess(StartProcessByMessageCmd(process.id, payload)).get(1, TimeUnit.MINUTES)

    assertThat(instance(started)?.variables).isEqualTo(payload)
  }

  @Test
  fun `a message that only a waiting instance takes fails the future and names that instance`() {
    val process = waitsWithoutKey()
    deployment.deploy(bundle(process)).get()
    val waiting = api.startProcess(StartProcessByDefinitionCmd(process.id)).get()

    val failure = messageFailure(StartProcessByMessageCmd(process.id, mapOf("order" to 1)))

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("The instance ${waiting.instanceId}")
    assertThat(instance(waiting)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(instance(waiting)?.variables).isEqualTo(mapOf("order" to 1))
    assertThat(engine.instances(process)).hasSize(1)
  }

  @Test
  fun `a start by message whose answer is lost has started one instance, and is not repeated`() {
    val process = deployed("started-by-message")

    relayed(Duration.ofSeconds(1)) { relay, behindRelay ->
      relay.swallowAnswers(true)

      assertThatThrownBy { StartProcessApiImpl(behindRelay.commands).startProcess(StartProcessByMessageCmd(process.id)).get(1, TimeUnit.MINUTES) }
        .cause()
        .isInstanceOf(ZenBpmException.OutcomeUnknown::class.java)
    }

    assertThat(engine.instances(process)).hasSize(1)
  }

  private fun messageFailure(command: StartProcessByMessageCmd): ZenBpmException {
    val future = api.startProcess(command)
    assertThatThrownBy { future.get(1, TimeUnit.MINUTES) }.cause().isInstanceOf(ZenBpmException::class.java)
    return future.exceptionNow() as ZenBpmException
  }

  /** Runs [work] on a thread for each number, none of which begins before all are there. */
  private fun <T> simultaneously(times: Int, work: (Int) -> T): List<Result<T>> = Executors.newVirtualThreadPerTaskExecutor().use { threads ->
    val ready = CountDownLatch(times)
    List(times) { number ->
      threads.submit<Result<T>> {
        ready.countDown()
        ready.await()
        runCatching { work(number) }
      }
    }.map { it.get() }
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

  private fun json(path: String): JsonNode = ObjectMapper().readTree(engine.requests.get(path).body())

  private fun address() = ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")

  private fun relayed(requestTimeout: Duration, test: (TcpRelay, EngineUnderTest) -> Unit) = TcpRelay.to(address()).use { relay ->
    EngineUnderTest("http://${relay.address}", requestTimeout).use { test(relay, it) }
  }
}
