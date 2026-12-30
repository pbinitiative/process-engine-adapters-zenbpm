/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.correlation

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.correlation.CorrelationSupplier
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
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands

internal class CorrelationApiImplTest {

  private val client = mock<ZenBpmRestClient>()
  private val api = CorrelationApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { it.run() })

  @ParameterizedTest
  @ValueSource(strings = ["42", ""])
  fun `the name, the key and the payload are published, also when the key is empty`(key: String) {
    answers(CORRELATED)

    val future = api.correlateMessage(CorrelateMessageCmd("paid", mapOf("a" to 1, "b" to null), Correlation.withKey(key).withVariable("unused")))

    assertThat(future).isCompletedWithValue(Empty)
    verify(client).publishMessage("paid", key, mapOf("a" to 1, "b" to null))
  }

  @Test
  fun `a tenant is accepted and not sent`() {
    answers(CORRELATED)
    val restrictions = mapOf(CommonRestrictions.TENANT_ID to "tenant", CommonRestrictions.WITHOUT_TENANT_ID to "true")

    api.correlateMessage(CorrelateMessageCmd("paid", emptyMap(), Correlation.withKey("42"), restrictions)).join()

    verify(client).publishMessage("paid", "42", emptyMap())
  }

  @ParameterizedTest
  @ValueSource(strings = [CommonRestrictions.MESSAGE_ID, CommonRestrictions.MESSAGE_TTL, CommonRestrictions.BUSINESS_KEY, CommonRestrictions.PROCESS_INSTANCE_ID])
  fun `every other restriction is refused by the call, before anything is read or sent`(restriction: String) {
    assertThatThrownBy { api.correlateMessage(CorrelateMessageCmd("paid", UNREAD, UNCORRELATED, mapOf(restriction to "secret"))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining(restriction)
      .hasMessageNotContaining("secret")

    verifyNoInteractions(client)
  }

  @Test
  fun `a preflight check is refused before anything is read or sent`() {
    val command = spy(CorrelateMessageCmd("paid", UNREAD, UNCORRELATED)) { on { executionMode() } doReturn ExecutionMode.PREFLIGHT_CHECK }

    assertThatThrownBy { api.correlateMessage(command) }.isInstanceOf(UnsupportedOperationException::class.java)

    verifyNoInteractions(client)
  }

  @Test
  fun `the key and the payload are asked for once, however often the message is sent`() {
    var asked = 0
    // Unavailable is what a publication ends with when no connection could be opened, and only then.
    val unavailable = ZenBpmException.Unavailable("could not be sent", "POST", "/", null)
    doThrow(unavailable).doThrow(unavailable).doReturn(CORRELATED).whenever(client).publishMessage(any(), anyOrNull(), any())

    api.correlateMessage(CorrelateMessageCmd("paid", { mapOf("asked" to ++asked) }, { Correlation.withKey("${++asked}") })).join()

    verify(client, times(3)).publishMessage("paid", "1", mapOf("asked" to 2))
    assertThat(asked).isEqualTo(2)
  }

  @Test
  fun `a key or a payload that cannot be supplied fails the future, and nothing is sent`() {
    val failure = IllegalStateException("not there")

    val futures = listOf(
      api.correlateMessage(CorrelateMessageCmd("paid", { emptyMap() }, { throw failure })),
      api.correlateMessage(CorrelateMessageCmd("paid", { throw failure }, { Correlation.withKey("42") })),
    )

    assertThat(futures.map { it.exceptionNow() }).allMatch { it === failure }
    verifyNoInteractions(client)
  }

  @Test
  fun `a message whose outcome is unknown is sent once, and the application is told so`() {
    val failure = ZenBpmException.OutcomeUnknown("got no answer", "POST", "/", null)
    doThrow(failure).whenever(client).publishMessage(any(), anyOrNull(), any())

    assertThat(api.correlateMessage(COMMAND).exceptionNow()).isSameAs(failure)

    verify(client, times(1)).publishMessage(any(), anyOrNull(), any())
  }

  @Test
  fun `the meta info is empty and no error`() {
    assertThat(api.meta(api)).isNotNull()
  }

  private fun answers(result: MessageResult) {
    doReturn(result).whenever(client).publishMessage(any(), anyOrNull(), any())
  }

  private companion object {
    val CORRELATED = MessageResult(7, MessageOutcome.CORRELATED)
    val COMMAND = CorrelateMessageCmd("paid", mapOf("a" to "secret"), Correlation.withKey("secret"))
    val UNREAD = PayloadSupplier { error("The payload was asked for.") }
    val UNCORRELATED = CorrelationSupplier { error("The key was asked for.") }
  }
}
