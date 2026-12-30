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
import org.mockito.kotlin.doAnswer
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
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import java.time.Duration
import java.util.concurrent.CompletableFuture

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
  fun `a message that started an instance completes the future, and a warning names both without the data of the application`() {
    answers(MessageResult(7, MessageOutcome.STARTED))
    val started = logged { assertThat(api.correlateMessage(COMMAND)).isCompletedWithValue(Empty) }
    answers(CORRELATED)
    val correlated = logged { api.correlateMessage(COMMAND).join() }

    assertThat(started).contains("WARN", "PROCESS-ENGINE-ZENBPM-133", "'paid'", " 7.").doesNotContain("secret")
    assertThat(correlated).isEmpty()
  }

  @Test
  fun `an outcome this version does not know completes the future, and nothing is claimed about it`() {
    answers(MessageResult(7, MessageOutcome.UNKNOWN))

    val log = logged { assertThat(api.correlateMessage(COMMAND)).isCompletedWithValue(Empty) }

    assertThat(log).isEmpty()
  }

  /** Also not while the window is open: an older engine answers like this to a message that was taken. */
  @Test
  fun `an answer that names no outcome fails the future as unknown, and the message is sent once`() {
    answers(MessageResult())

    listOf(api, patient(Duration.ofSeconds(30))).forEach {
      assertThat(it.correlateMessage(COMMAND).exceptionNow())
        .isInstanceOfSatisfying(ZenBpmException.OutcomeUnknown::class.java) { failure -> assertThat(failure.status).isEqualTo(201) }
        .hasMessageContainingAll("'paid'", "does not say what it did", "event sub-process", "older")
        .hasMessageNotContaining("secret")
    }

    verify(client, times(2)).publishMessage(any(), anyOrNull(), any())
  }

  /** The messages before it were answered 404, and each of them may have had an effect. */
  @Test
  fun `an answer that names no outcome does not hide the messages that were sent before it`() {
    doThrow(NOT_WAITING).doThrow(NOT_WAITING).doReturn(MessageResult()).whenever(client).publishMessage(any(), anyOrNull(), any())

    assertThat(patient(Duration.ofSeconds(30)).correlateMessage(COMMAND).exceptionNow())
      .isInstanceOfSatisfying(ZenBpmException.OutcomeUnknown::class.java) { assertThat(it.status).isEqualTo(201) }
      .hasMessageContainingAll("does not say what it did", "This was attempt 3.")

    verify(client, times(3)).publishMessage(any(), anyOrNull(), any())
  }

  @Test
  fun `a caller who gives up ends the window, and no further message is sent`() {
    val queued = mutableListOf<Runnable>()
    lateinit var future: CompletableFuture<Empty>
    var sent = 0
    doAnswer {
      if (++sent == 3) future.cancel(false)
      throw NOT_WAITING
    }.whenever(client).publishMessage(any(), anyOrNull(), any())

    future = CorrelationApiImpl(EngineCommands(client, ZenBpmCommandRetry(), queued::add), Duration.ofSeconds(10)).correlateMessage(COMMAND)
    queued.single().run()

    assertThat(sent).isEqualTo(3)
    assertThat(future).isCancelled()
  }

  @Test
  fun `a message nothing waits for fails the future after one attempt, and the text says what the answer can hide`() {
    doThrow(NOT_WAITING).whenever(client).publishMessage(any(), anyOrNull(), any())

    assertThat(api.correlateMessage(COMMAND).exceptionNow())
      .isInstanceOf(ZenBpmException.NotWaiting::class.java)
      .hasMessageContaining(IN_DOUBT)
      .hasMessageNotContainingAny("attempt", "secret")

    verify(client, times(1)).publishMessage(any(), anyOrNull(), any())
  }

  @Test
  fun `a 500 is in doubt as well and ends the window, and any other failure is passed on as it is`() {
    val broken = ZenBpmException.Permanent("broken", "POST", "/", 500)
    val refused = ZenBpmException.Permanent("refused", "POST", "/", 400)
    val patient = patient(Duration.ofSeconds(30))

    doThrow(broken).whenever(client).publishMessage(any(), anyOrNull(), any())
    assertThat(patient.correlateMessage(COMMAND).exceptionNow())
      .isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(500) }
      .hasMessageContaining(IN_DOUBT)
    doThrow(refused).whenever(client).publishMessage(any(), anyOrNull(), any())
    assertThat(patient.correlateMessage(COMMAND).exceptionNow()).isSameAs(refused)

    verify(client, times(2)).publishMessage(any(), anyOrNull(), any())
  }

  @Test
  fun `with a window the message is sent until something takes it, with the key and the payload of the first time`() {
    var asked = 0
    doThrow(NOT_WAITING).doThrow(NOT_WAITING).doReturn(CORRELATED).whenever(client).publishMessage(any(), anyOrNull(), any())

    val future = patient(Duration.ofSeconds(30)).correlateMessage(CorrelateMessageCmd("paid", { mapOf("asked" to ++asked) }, { Correlation.withKey("${++asked}") }))

    assertThat(future).isCompletedWithValue(Empty)
    verify(client, times(3)).publishMessage("paid", "1", mapOf("asked" to 2))
  }

  @Test
  fun `a failure at the end of the window says that there were several messages`() {
    doThrow(NOT_WAITING).whenever(client).publishMessage(any(), anyOrNull(), any())

    assertThat(patient(Duration.ofSeconds(1)).correlateMessage(COMMAND).exceptionNow())
      .isInstanceOf(ZenBpmException.NotWaiting::class.java)
      .hasMessageContainingAll("This was attempt", IN_DOUBT)
  }

  @Test
  fun `a window that is negative or longer than a year is refused`() {
    listOf(Duration.ofMillis(-1), Duration.ofDays(366)).forEach {
      assertThatThrownBy { patient(it) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("$it")
    }
  }

  @Test
  fun `the meta info is empty and no error`() {
    assertThat(api.meta(api)).isNotNull()
  }

  private fun patient(window: Duration) = CorrelationApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { it.run() }, window)

  private fun answers(result: MessageResult) {
    doReturn(result).whenever(client).publishMessage(any(), anyOrNull(), any())
  }

  private companion object {
    const val IN_DOUBT = "The message 'paid' may have had an effect all the same"
    val NOT_WAITING = ZenBpmException.NotWaiting("nothing waits", "POST", "/v1/messages", 404)
    val CORRELATED = MessageResult(7, MessageOutcome.CORRELATED)
    val COMMAND = CorrelateMessageCmd("paid", mapOf("a" to "secret"), Correlation.withKey("secret"))
    val UNREAD = PayloadSupplier { error("The payload was asked for.") }
    val UNCORRELATED = CorrelationSupplier { error("The key was asked for.") }
  }
}
