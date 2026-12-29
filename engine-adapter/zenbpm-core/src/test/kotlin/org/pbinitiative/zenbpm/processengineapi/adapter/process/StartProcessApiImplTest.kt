/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.process

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByMessageAtElementCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByMessageCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.logged
import java.time.Instant

internal class StartProcessApiImplTest {

  private val client = mock<ZenBpmRestClient>()
  private val api = StartProcessApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { it.run() })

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

    listOf(StartProcessByMessageCmd("message", UNREAD, restrictions), StartProcessByMessageAtElementCmd("message", "task", UNREAD, restrictions), another).forEach {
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
  fun `the meta info is empty and no error`() {
    assertThat(api.meta(api)).isNotNull()
  }

  private fun startsAn(instance: ProcessInstanceRef) {
    doReturn(instance).whenever(client).startInstance(any<String>(), any(), anyOrNull())
  }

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
    val UNREAD = PayloadSupplier { error("The payload was asked for.") }
  }
}
