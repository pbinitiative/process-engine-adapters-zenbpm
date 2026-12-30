/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.process

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionAtElementCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByMessageAtElementCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByMessageCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageOutcome
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.Page
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessDefinitionRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import java.time.Duration
import java.time.Instant

internal class StartProcessApiImplTest {

  private val client = mock<ZenBpmRestClient>()
  private val api = StartProcessApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { it.run() }, lookupTime = Duration.ofMillis(200))

  @Test
  fun `the information names the instance, its definition and its process, and no tenant`() {
    startsAn(instance())

    val information = api.startProcess(StartProcessByDefinitionCmd("order", mapOf("a" to 1))).join()

    assertThat(information).isEqualTo(
      ProcessInformation("7", mapOf("processDefinitionId" to "5", "processDefinitionKey" to "order", "processInstanceId" to "7"))
    )
    verify(client).startInstance("order", mapOf("a" to 1), null)
  }

  @Test
  fun `the business key is sent, and the other restrictions are not`() {
    startsAn(instance())
    val restrictions = mapOf(
      CommonRestrictions.BUSINESS_KEY to "42",
      CommonRestrictions.TENANT_ID to "tenant",
      CommonRestrictions.WITHOUT_TENANT_ID to "true",
      CommonRestrictions.PROCESS_DEFINITION_KEY to "another",
    )

    api.startProcess(StartProcessByDefinitionCmd("order", emptyMap(), restrictions)).join()

    verify(client).startInstance("order", emptyMap(), "42")
  }

  /** A caller may use its map again for the next start. */
  @Test
  fun `the business key is the one the command had when it was given`() {
    startsAn(instance())
    val restrictions = mutableMapOf(CommonRestrictions.BUSINESS_KEY to "42")
    val waiting = mutableListOf<Runnable>()

    StartProcessApiImpl(EngineCommands(client, ZenBpmCommandRetry(), waiting::add)).startProcess(StartProcessByDefinitionCmd("order", emptyMap(), restrictions))
    restrictions[CommonRestrictions.BUSINESS_KEY] = "43"
    waiting.single().run()

    verify(client).startInstance("order", emptyMap(), "42")
  }

  @Test
  fun `a restriction that is not supported is refused before anything is read or sent`() {
    val command = StartProcessByDefinitionCmd("order", UNREAD, mapOf(CommonRestrictions.CORRELATION_KEY to "secret"))

    assertThatThrownBy { api.startProcess(command) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining(CommonRestrictions.CORRELATION_KEY)
      .hasMessageNotContaining("secret")

    verifyNoInteractions(client)
  }

  @Test
  fun `a preflight check is refused before anything is read or sent`() {
    val command = spy(StartProcessByDefinitionCmd("order", UNREAD)) { on { executionMode() } doReturn ExecutionMode.PREFLIGHT_CHECK }

    assertThatThrownBy { api.startProcess(command) }.isInstanceOf(UnsupportedOperationException::class.java)

    verifyNoInteractions(client)
  }

  @Test
  fun `a command that is not supported is refused by its name alone`() {
    val restrictions = mapOf(CommonRestrictions.BUSINESS_KEY to "secret")
    val another = object : StartProcessCommand {
      override fun get(): Map<String, Any?> = UNREAD.get()
      override fun toString() = "secret"
    }

    listOf(StartProcessByMessageAtElementCmd("message", "task", UNREAD, restrictions), another).forEach {
      assertThatThrownBy { api.startProcess(it) }
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasMessageStartingWith("Unsupported start command")
        .hasMessageContaining(it.javaClass.simpleName)
        .hasMessageNotContaining("secret")
    }

    verifyNoInteractions(client)
  }

  @Test
  fun `the payload is asked for once, however often the start is sent`() {
    var asked = 0
    // Unavailable is what a start ends with when no connection could be opened, and only then.
    val unavailable = ZenBpmException.Unavailable("could not be sent", "POST", "/", null)
    doThrow(unavailable).doThrow(unavailable).doReturn(instance()).whenever(client).startInstance(any<String>(), any(), anyOrNull())

    api.startProcess(StartProcessByDefinitionCmd("order", { mapOf("asked" to ++asked) })).join()

    verify(client, times(3)).startInstance("order", mapOf("asked" to 1), null)
    assertThat(asked).isEqualTo(1)
  }

  @Test
  fun `a payload that cannot be supplied fails the future, and nothing is sent`() {
    val failure = IllegalStateException("no payload")

    val future = api.startProcess(StartProcessByDefinitionCmd("order", { throw failure }))

    assertThat(future.exceptionNow()).isSameAs(failure)
    verifyNoInteractions(client)
  }

  @Test
  fun `a start whose outcome is unknown is sent once, and the application is told so`() {
    val failure = ZenBpmException.OutcomeUnknown("got no answer", "POST", "/", null)
    doThrow(failure).whenever(client).startInstance(any<String>(), any(), anyOrNull())

    val future = api.startProcess(StartProcessByDefinitionCmd("order"))

    assertThat(future.exceptionNow()).isSameAs(failure)
    verify(client, times(1)).startInstance(any<String>(), any(), anyOrNull())
  }

  @Test
  fun `only an instance that has failed is warned of, without the data of the application`() {
    val command = StartProcessByDefinitionCmd("order", mapOf("a" to "secret"), mapOf(CommonRestrictions.BUSINESS_KEY to "secret"))
    startsAn(instance(ProcessInstanceState.FAILED))
    val failed = logged { api.startProcess(command).join() }
    startsAn(instance(ProcessInstanceState.COMPLETED))
    val completed = logged { api.startProcess(command).join() }

    assertThat(failed).contains("WARN", "PROCESS-ENGINE-ZENBPM-102", " 7 ", "'order'").doesNotContain("secret")
    assertThat(completed).isEmpty()
  }

  @Test
  fun `a start at an element takes the highest version, and of two with that version the higher key`() {
    knows(definition(9, version = 1), definition(5, version = 2), definition(6, version = 2), definition(4, version = 2))
    startsAtAnElement(instance().copy(bpmnProcessId = null, processDefinitionKey = 6, activeElementInstances = null))

    val information = api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task", mapOf("a" to 1))).join()

    verify(client).startInstanceAt(6, listOf("task"), mapOf("a" to 1))
    assertThat(information).isEqualTo(
      ProcessInformation("7", mapOf("processDefinitionId" to "6", "processDefinitionKey" to "order", "processInstanceId" to "7"))
    )
  }

  @Test
  fun `a process a node of the engine has not seen yet is looked for again`() {
    doReturn(page(), page(), page(definition(5))).whenever(client).processDefinitions(any(), any(), any(), any())
    startsAtAnElement(instance())
    var asked = 0

    api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task", { mapOf("asked" to ++asked) })).join()

    verify(client, times(3)).processDefinitions("order", onlyLatest = true)
    verify(client, times(1)).startInstanceAt(5, listOf("task"), mapOf("asked" to 1))
  }

  @Test
  fun `a process that is not found fails like an unknown one, and claims no answer nobody gave`() {
    knows()

    val failure = api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task")).exceptionNow()

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("no process 'order'").hasMessageNotContaining("404")
    verify(client, never()).startInstanceAt(any(), any(), any())
  }

  /** The time the documents name. */
  @Test
  fun `a process is looked for two seconds unless told otherwise`() {
    knows()
    val patient = StartProcessApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { it.run() })

    val began = System.nanoTime()
    patient.startProcess(StartProcessByDefinitionAtElementCmd("order", "task"))

    assertThat(Duration.ofNanos(System.nanoTime() - began)).isBetween(Duration.ofMillis(1990), Duration.ofSeconds(20))
  }

  @Test
  fun `a business key is refused at an element before anything is read or sent, and a tenant is not`() {
    val restrictions = mapOf(CommonRestrictions.TENANT_ID to "tenant")
    listOf(CommonRestrictions.BUSINESS_KEY, CommonRestrictions.CORRELATION_KEY).forEach {
      assertThatThrownBy { api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task", UNREAD, restrictions + (it to "secret"))) }
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasMessageNotContaining("secret")
    }
    verifyNoInteractions(client)

    knows(definition(5))
    startsAtAnElement(instance())
    assertThat(api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task", emptyMap(), restrictions)).join().instanceId).isEqualTo("7")
  }

  @Test
  fun `a preflight check at an element is refused before anything is read or sent`() {
    val command = spy(StartProcessByDefinitionAtElementCmd("order", "task", UNREAD)) { on { executionMode() } doReturn ExecutionMode.PREFLIGHT_CHECK }

    assertThatThrownBy { api.startProcess(command) }.isInstanceOf(UnsupportedOperationException::class.java)

    verifyNoInteractions(client)
  }

  @ParameterizedTest
  @ValueSource(ints = [404, 409, 500])
  fun `an answer that may follow a start at an element says so`(status: Int) {
    assertInDoubt(failsAtAnElement(ZenBpmException.Permanent("refused", "POST", "/", status)), status)
  }

  @ParameterizedTest
  @ValueSource(ints = [409, 500])
  fun `an answer that may follow a start by definition says so`(status: Int) {
    assertInDoubt(failsByDefinition(ZenBpmException.Permanent("refused", "POST", "/", status)), status)
  }

  @Test
  fun `another failure of a start is passed on as it is, and the start is sent once`() {
    val refused = ZenBpmException.Permanent("refused", "POST", "/", 400)
    val unknownProcess = ZenBpmException.Permanent("no such process", "POST", "/", 404)
    val noAnswer = ZenBpmException.OutcomeUnknown("no answer", "POST", "/", 502)

    listOf(refused, noAnswer).forEach { assertThat(failsAtAnElement(it)).isSameAs(it) }
    listOf(refused, unknownProcess, noAnswer).forEach { assertThat(failsByDefinition(it)).isSameAs(it) }

    verify(client, times(2)).startInstanceAt(any(), any(), any())
    verify(client, times(3)).startInstance(any<String>(), any(), anyOrNull())
  }

  @Test
  fun `a lookup that fails has started nothing`() {
    val failure = ZenBpmException.Permanent("broken", "GET", "/", 500)
    doThrow(failure).whenever(client).processDefinitions(any(), any(), any(), any())

    assertThat(api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task")).exceptionNow()).isSameAs(failure)
  }

  @Test
  fun `an instance that failed at its element is warned of under the process of the command`() {
    knows(definition(5))
    startsAtAnElement(instance(ProcessInstanceState.FAILED).copy(bpmnProcessId = null, activeElementInstances = null))

    val log = logged { api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task")).join() }

    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-102", " 7 ", "'order'")
  }

  @Test
  fun `a start by message publishes the payload without a key, and returns the instance the answer names`() {
    answersTheMessage(MessageResult(7, MessageOutcome.STARTED))
    val restrictions = mapOf(CommonRestrictions.TENANT_ID to "tenant", CommonRestrictions.PROCESS_DEFINITION_KEY to "another")

    val information = api.startProcess(StartProcessByMessageCmd("ordered", mapOf("a" to 1), restrictions)).join()

    assertThat(information).isEqualTo(ProcessInformation("7", mapOf("processInstanceId" to "7")))
    verify(client).publishMessage("ordered", null, mapOf("a" to 1))
  }

  @Test
  fun `a business key is refused at a start by message before anything is read or sent`() {
    listOf(CommonRestrictions.BUSINESS_KEY, CommonRestrictions.CORRELATION_KEY).forEach {
      assertThatThrownBy { api.startProcess(StartProcessByMessageCmd("ordered", UNREAD, mapOf(it to "secret"))) }
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasMessageNotContaining("secret")
    }

    verifyNoInteractions(client)
  }

  @Test
  fun `a preflight check of a start by message is refused before anything is read or sent`() {
    val command = spy(StartProcessByMessageCmd("ordered", UNREAD)) { on { executionMode() } doReturn ExecutionMode.PREFLIGHT_CHECK }

    assertThatThrownBy { api.startProcess(command) }.isInstanceOf(UnsupportedOperationException::class.java)

    verifyNoInteractions(client)
  }

  @Test
  fun `a message that could not be sent is sent again with the same payload`() {
    var asked = 0
    val unavailable = ZenBpmException.Unavailable("could not be sent", "POST", "/", null)
    doThrow(unavailable).doReturn(MessageResult(7, MessageOutcome.STARTED)).whenever(client).publishMessage(any(), anyOrNull(), any())

    api.startProcess(StartProcessByMessageCmd("ordered", { mapOf("asked" to ++asked) })).join()

    verify(client, times(2)).publishMessage("ordered", null, mapOf("asked" to 1))
  }

  @Test
  fun `a message nothing takes or whose next step fails is sent once, and the text names it and says what may have happened`() {
    listOf(ZenBpmException.NotWaiting("refused", "POST", "/", 404), ZenBpmException.Permanent("refused", "POST", "/", 500)).forEach {
      assertThat(failsByMessage(it)).hasSameClassAs(it).hasCause(it).hasMessageContaining("The message 'ordered' may have had an effect all the same")
    }
    val noAnswer = ZenBpmException.OutcomeUnknown("no answer", "POST", "/", 502)
    assertThat(failsByMessage(noAnswer)).isSameAs(noAnswer)

    verify(client, times(3)).publishMessage(any(), anyOrNull(), any())
  }

  @Test
  fun `a start by message that a waiting instance took fails the future for good, and names that instance`() {
    answersTheMessage(MessageResult(7, MessageOutcome.CORRELATED))

    assertThat(api.startProcess(StartProcessByMessageCmd("ordered", mapOf("a" to "secret"))).exceptionNow())
      .isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(201) }
      .hasMessageContainingAll("The message 'ordered' started no instance", "The instance 7", "without a correlation key, or with an empty one", "does not say that it has the payload")
      .hasMessageNotContaining("secret")

    verify(client, times(1)).publishMessage(any(), anyOrNull(), any())
  }

  /** No body; no key; no outcome; an outcome of a newer engine. */
  @Test
  fun `a start by message whose answer does not say what happened fails the future as unknown`() {
    listOf(MessageResult(), MessageResult(null, MessageOutcome.STARTED), MessageResult(null, MessageOutcome.CORRELATED), MessageResult(7, null), MessageResult(7, MessageOutcome.UNKNOWN)).forEach {
      answersTheMessage(it)

      assertThat(api.startProcess(StartProcessByMessageCmd("ordered")).exceptionNow())
        .describedAs("$it")
        .isInstanceOfSatisfying(ZenBpmException.OutcomeUnknown::class.java) { failure -> assertThat(failure.status).isEqualTo(201) }
        .hasMessageContainingAll("'ordered'", "does not say what it did", "before you repeat this")
    }
  }

  @Test
  fun `the meta info is empty and no error`() {
    assertThat(api.meta(api)).isNotNull()
  }

  private fun startsAn(instance: ProcessInstanceRef) {
    doReturn(instance).whenever(client).startInstance(any<String>(), any(), anyOrNull())
  }

  private fun startsAtAnElement(instance: ProcessInstanceRef) {
    doReturn(instance).whenever(client).startInstanceAt(any(), any(), any())
  }

  private fun failsAtAnElement(failure: ZenBpmException): Throwable {
    knows(definition(5))
    doThrow(failure).whenever(client).startInstanceAt(any(), any(), any())
    return api.startProcess(StartProcessByDefinitionAtElementCmd("order", "task")).exceptionNow()
  }

  private fun failsByDefinition(failure: ZenBpmException): Throwable {
    doThrow(failure).whenever(client).startInstance(any<String>(), any(), anyOrNull())
    return api.startProcess(StartProcessByDefinitionCmd("order")).exceptionNow()
  }

  private fun answersTheMessage(result: MessageResult) {
    doReturn(result).whenever(client).publishMessage(any(), anyOrNull(), any())
  }

  private fun failsByMessage(failure: ZenBpmException): Throwable {
    doThrow(failure).whenever(client).publishMessage(any(), anyOrNull(), any())
    return api.startProcess(StartProcessByMessageCmd("ordered")).exceptionNow()
  }

  private fun assertInDoubt(failure: Throwable, status: Int) {
    assertThat(failure).isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(status) }
    assertThat(failure).hasMessageContaining(IN_DOUBT)
  }

  private fun knows(vararg definitions: ProcessDefinitionRef) {
    doReturn(page(*definitions)).whenever(client).processDefinitions(any(), any(), any(), any())
  }

  private fun page(vararg definitions: ProcessDefinitionRef) = Page(definitions.toList(), definitions.size.toLong(), last = true)

  private fun definition(key: Long, version: Int = 1) = ProcessDefinitionRef(key, "order", version)

  private fun instance(state: ProcessInstanceState = ProcessInstanceState.ACTIVE) = ProcessInstanceRef(
    key = 7,
    processDefinitionKey = 5,
    bpmnProcessId = "order",
    version = 1,
    createdAt = Instant.EPOCH,
    state = state,
    processType = ProcessType.DEFAULT,
    variables = mapOf("a" to "secret"),
    businessKey = "secret",
    activeElementInstances = emptyList(),
  )

  private companion object {
    const val IN_DOUBT = "An instance may exist all the same"
    val UNREAD = PayloadSupplier { error("The payload was asked for.") }
  }
}
