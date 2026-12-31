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
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageOutcome
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessDefinitionRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.resource
import org.pbinitiative.zenbpm.processengineapi.adapter.task.eventually
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.pbinitiative.zenbpm.processengineapi.adapter.waitsWithoutKey
import java.io.IOException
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
  fun `a deployed DMN file is in the engine under the returned key`() {
    val decisions = TestModel.dmn("result-shapes")

    val information = api.deploy(decisionBundle(decisions)).get()

    val definition = engine.requests.get("/v1/dmn-resource-definitions/${information.deploymentKey}")
    assertThat(definition.statusCode()).isEqualTo(200)
    assertThat(definition.body()).contains(""""dmnResourceDefinitionId":"${decisions.id}"""")
    assertThat(engine.requests.get("/v1/dmn-resource-definitions?dmnResourceDefinitionId=${decisions.id}").body()).contains(""""key":${information.deploymentKey}""", """"totalCount":1""")
  }

  @Test
  fun `a bundle has decisions and the process that asks one, and an instance goes through its business rule task`() {
    val decisions = TestModel.dmn("result-shapes")
    val process = TestModel.bpmn("asks-decision").with("decision-to-ask", "${decisions.id}-object")

    val keys = api.deploy(DeployBundleCommand(listOf(decisions.resource("${decisions.id}.dmn"), process.resource()))).get().deploymentKey.split(",")
    val instance = engine.client.startInstance(process.id, mapOf("score" to 12))

    assertThat(keys).hasSize(2)
    assertThat(engine.requests.get("/v1/dmn-resource-definitions/${keys[0]}").statusCode()).isEqualTo(200)
    assertThat("${instance.processDefinitionKey}").isEqualTo(keys[1])
    assertThat(instance.state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(engine.client.instance(instance.key)?.variables).containsEntry("answer", mapOf("discount" to 20, "reason" to "high"))
  }

  /** Why the DMN file belongs in front. */
  @Test
  fun `an instance that asks a decision nobody has deployed yet fails, and one that starts afterwards does not`() {
    val decisions = TestModel.dmn("result-shapes")
    val process = TestModel.bpmn("asks-decision").with("decision-to-ask", "${decisions.id}-object")

    api.deploy(bundle(process)).get()
    val early = engine.client.startInstance(process.id, mapOf("score" to 12))
    api.deploy(decisionBundle(decisions)).get()
    val late = engine.client.startInstance(process.id, mapOf("score" to 12))

    assertThat(early.state).isEqualTo(ProcessInstanceState.FAILED)
    assertThat(late.state).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  @Test
  fun `the same DMN file again has the same key, also with other white space`() {
    val decisions = TestModel.dmn("result-shapes")

    val first = api.deploy(decisionBundle(decisions)).get()

    assertThat(api.deploy(decisionBundle(decisions)).get()).isEqualTo(first)
    assertThat(api.deploy(decisionBundle(decisions.with("  <decision ", "\n      <decision "))).get()).isEqualTo(first)
  }

  @Test
  fun `an older DMN file that is deployed again becomes the latest one, also with a version tag, and the tag keeps its content`() {
    fun TestModel.tagged(tag: String) = with("<variable id=\"valueVariable\"", "<extensionElements><versionTag value=\"$tag\"/></extensionElements><variable id=\"valueVariable\"")
    val decisions = TestModel.dmn("result-shapes")
    val decision = "${decisions.id}-value"
    val older = decisions.tagged("1.0")
    val newer = decisions.with("a bare value", "a later value").tagged("1.1")

    val keys = listOf(older, newer, older).map { api.deploy(decisionBundle(it)).get().deploymentKey }

    assertThat(keys).doesNotHaveDuplicates()
    assertThat(engine.client.evaluateDecision(decision).output.convertTo(String::class.java)).isEqualTo("a bare value")
    assertThat(engine.client.evaluateDecision(decision, versionTag = "1.1").output.convertTo(String::class.java)).isEqualTo("a later value")
  }

  /** For the engine they are versions of one file, and each is only compared with the latest of them. */
  @Test
  fun `two DMN files with one id for their definitions are both evaluated, and are new versions at each deployment`() {
    val first = TestModel.dmn("result-shapes")
    val second = first.with("${first.id}-", "${first.id}-second-").with("a bare value", "another value")
    val bundle = { DeployBundleCommand(listOf(first.resource("first.dmn"), second.resource("second.dmn"))) }

    val keys = List(2) { api.deploy(bundle()).get().deploymentKey.split(",") }.flatten()

    assertThat(keys).hasSize(4).doesNotHaveDuplicates()
    assertThat(engine.client.evaluateDecision("${first.id}-value").output.convertTo(String::class.java)).isEqualTo("a bare value")
    assertThat(engine.client.evaluateDecision("${first.id}-second-value").output.convertTo(String::class.java)).isEqualTo("another value")
  }

  @Test
  fun `a DMN file the engine refuses fails the future`() {
    val broken = TestModel.dmn("result-shapes").with("<text>score</text>", "<text>score +</text>")

    assertThatThrownBy { api.deploy(decisionBundle(broken)).get() }
      .cause()
      .isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(400) }
      .hasMessageContaining("'${broken.id}.dmn' was not deployed")
  }

  /** Why the adapter refuses them. */
  @Test
  fun `the engine takes DMN files of which nobody can evaluate anything, or only a part, and the adapter does not`() {
    val decisions = TestModel.dmn("result-shapes")
    val process = TestModel.bpmn("service-task")
    val twoOfOneId = decisions.with("${decisions.id}-list", "${decisions.id}-object")
    val twoRoots = decisions.with("</definitions>", "</definitions><definitions id=\"second\"><decision id=\"${decisions.id}-lost\"/></definitions>")

    for (file in listOf(process, twoOfOneId, twoRoots)) {
      assertThatThrownBy { api.deploy(decisionBundle(file)) }.isInstanceOf(IllegalArgumentException::class.java)
      assertThat(engine.requests.deploy("/v1/dmn-resource-definitions", file).statusCode()).isEqualTo(201)
    }

    assertThatThrownBy { engine.client.evaluateDecision("${decisions.id}-lost") }.isInstanceOf(ZenBpmException.Permanent::class.java)
    engine.requests.deploy("/v1/dmn-resource-definitions", twoOfOneId)
    assertThat(engine.client.evaluateDecision("${decisions.id}-object", mapOf("score" to 12)).decision.name).isEqualTo("Object")
  }

  /** Known before the first call, so that nothing in front of such a file is deployed. */
  @ParameterizedTest
  @ValueSource(strings = ["version=\"1.0\" encoding=\"ISO-8859-1\"", "version=\"1.0\" encoding=\"UTF8\"", "version=\"1.1\" encoding=\"UTF-8\""])
  fun `the engine refuses a file for what it declares, and the adapter refuses the bundle`(declaration: String) {
    val process = TestModel.bpmn("service-task")
    val files = listOf(TestModel.dmn("result-shapes") to "dmn-resource-definitions", TestModel.bpmn("service-task") to "process-definitions")

    for ((file, path) in files) {
      val declared = file.with("version=\"1.0\" encoding=\"UTF-8\"", declaration)
      val bundle = DeployBundleCommand(listOf(process.resource("first.bpmn"), declared.resource(if (path.startsWith("dmn")) "second.dmn" else "second.bpmn")))

      assertThatThrownBy { api.deploy(bundle) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("'second.")
      assertThat(engine.requests.deploy("/v1/$path", declared).statusCode()).isEqualTo(400)
    }
    assertThat(versions(process)).isEmpty()
  }

  /** On an engine of its own, which the evaluation ends. */
  @Test
  fun `the engine takes a decision that requires itself and ends when somebody evaluates it, and the adapter does not deploy it`() {
    val decisions = TestModel.dmn("result-shapes")
    val decision = "${decisions.id}-value"
    val circle = decisions.with("<literalExpression", "<informationRequirement id=\"itself\"><requiredDecision href=\"#$decision\"/></informationRequirement><literalExpression")

    assertThatThrownBy { api.deploy(decisionBundle(circle)) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("'$decision'")

    ZenBpmEngineContainer().use { victim ->
      victim.start()
      val requests = EngineRequests(victim.restAddress)
      assertThat(requests.deploy("/v1/dmn-resource-definitions", circle).statusCode()).isEqualTo(201)

      assertThatThrownBy { requests.post("/v1/decision-definitions/$decision/evaluate", """{"bindingType":"latest"}""") }.isInstanceOf(IOException::class.java)

      eventually { !victim.isRunning }
      assertThat(victim.logs).contains("stack overflow")
    }
  }

  /** Each stands in the place of the service task of a model that deploys, so it is the element that is refused. */
  @ParameterizedTest
  @ValueSource(strings = ["scriptTask", "task", "complexGateway", "transaction", "adHocSubProcess"])
  fun `a model with an element the engine does not know is refused, and the element is named`(element: String) {
    val known = TestModel.bpmn("service-task")
    val process = known.with("bpmn:serviceTask", "bpmn:$element")

    assertThatThrownBy { api.deploy(bundle(process)).get() }
      .cause()
      .isInstanceOf(ZenBpmException.Permanent::class.java)
      .hasMessageContainingAll("400", element)

    assertThat(versions(process)).isEmpty()
    api.deploy(bundle(known)).get()
  }

  /** Each stands in the place of a message, once at a catch event and once at a boundary event. */
  @ParameterizedTest
  @ValueSource(strings = ["conditional", "escalation", "compensate", "cancel"])
  fun `so is one with a catch or a boundary event of a kind the engine does not know`(kind: String) {
    listOf("waits-for-message", "boundary-message").map(TestModel::bpmn).forEach { known ->
      val process = known.with("<bpmn:messageEventDefinition id=\"definition\" messageRef=\"message\"/>", "<bpmn:${kind}EventDefinition id=\"definition\"/>")

      assertThatThrownBy { api.deploy(bundle(process)).get() }
        .cause()
        .isInstanceOf(ZenBpmException.Permanent::class.java)
        .hasMessageContainingAll("400", "${kind}EventDefinition")
      assertThat(versions(process)).isEmpty()
    }
  }

  /** Nothing tells the application, as with a signal, see decision 26 in the repository's DECISIONS.md. */
  @Test
  fun `a start or an end event of such a kind, and a loop, run as if the model did not have them`() {
    val process = TestModel.bpmn("service-task")
      .with("<bpmn:startEvent id=\"start\">", "<bpmn:startEvent id=\"start\"><bpmn:conditionalEventDefinition id=\"condition\"/>")
      .with("<bpmn:incoming>to-end</bpmn:incoming>", "<bpmn:incoming>to-end</bpmn:incoming><bpmn:escalationEventDefinition id=\"escalation\"/>")
      .with("</bpmn:serviceTask>", "<bpmn:standardLoopCharacteristics id=\"loop\" loopMaximum=\"3\"/></bpmn:serviceTask>")
    api.deploy(bundle(process)).get()

    val instance = engine.client.startInstance(process.id).key
    engine.client.completeJob(engine.client.jobs(JobFilter(processInstanceKey = instance)).items.single().key)

    assertThat(engine.client.instance(instance)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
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

  @Test
  fun `a DMN file whose answer is lost is repeated, and there is one version`() {
    TcpRelay.to(ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")).use { relay ->
      EngineUnderTest("http://${relay.address}", requestTimeout = Duration.ofSeconds(1)).use { behindRelay ->
        val decisions = TestModel.dmn("result-shapes")
        val versions = { engine.requests.get("/v1/dmn-resource-definitions?dmnResourceDefinitionId=${decisions.id}").body() }
        relay.swallowAnswers(true)

        val future = DeploymentApiImpl(behindRelay.commands).deploy(decisionBundle(decisions))
        eventually { """"totalCount":1""" in versions() }
        assertThat(future).isNotDone()
        relay.swallowAnswers(false)

        assertThat(versions()).contains(""""key":${future.get(1, TimeUnit.MINUTES).deploymentKey}""", """"totalCount":1""")
      }
    }
  }

  private fun decisionBundle(decisions: TestModel) = DeployBundleCommand(listOf(decisions.resource("${decisions.id}.dmn")))

  private fun listed(process: TestModel): String = engine.requests.get("/v1/process-definitions?bpmnProcessId=${process.id}").body()

  private fun versions(process: TestModel): List<ProcessDefinitionRef> = engine.client.processDefinitions(process.id).items
}
