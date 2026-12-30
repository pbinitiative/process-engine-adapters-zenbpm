/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.decision

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.decision.DecisionByRefEvaluationCommand
import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationCommand
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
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
import org.pbinitiative.zenbpm.processengineapi.adapter.client.JacksonVariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionOutput
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.EvaluatedDecision
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands

internal class EvaluateDecisionApiImplTest {

  private val client = mock<ZenBpmRestClient>()
  private val api = EvaluateDecisionApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { it.run() })

  @Test
  fun `the latest version is evaluated, or the one with the tag`() {
    answer()

    assertThat(api.evaluateDecision(command()).join().asSingle().asType(Int::class.java)).isEqualTo(5)
    api.evaluateDecision(command(CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG to "1.0", CommonRestrictions.TENANT_ID to "t")).join()
    api.evaluateDecision(command(CommonRestrictions.WITHOUT_TENANT_ID to "")).join()

    verify(client, times(2)).evaluateDecision("discount", PAYLOAD, null)
    verify(client).evaluateDecision("discount", PAYLOAD, "1.0")
  }

  @Test
  fun `each supplier is asked once, also when the evaluation is repeated`() {
    doThrow(ZenBpmException.Unavailable("no answer", "POST", "/", null)).doReturn(RESULT).whenever(client).evaluateDecision(any(), any(), anyOrNull())
    var payloads = 0
    var restrictions = 0

    api.evaluateDecision(DecisionByRefEvaluationCommand("discount", PayloadSupplier { payloads++; PAYLOAD }) { restrictions++; emptyMap() }).join()

    verify(client, times(2)).evaluateDecision("discount", PAYLOAD, null)
    assertThat(payloads to restrictions).isEqualTo(1 to 1)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", " "])
  fun `a version tag without a text is refused, and nothing is sent`(tag: String) {
    assertThatThrownBy { api.evaluateDecision(command(CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG to tag)) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining(CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG)

    verifyNoInteractions(client)
  }

  @Test
  fun `another restriction is refused, and nothing is sent`() {
    assertThatThrownBy { api.evaluateDecision(command(CommonRestrictions.PROCESS_DEFINITION_KEY to "p")) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining(CommonRestrictions.PROCESS_DEFINITION_KEY)

    verifyNoInteractions(client)
  }

  @Test
  fun `another command is refused with its class and without its content`() {
    class ByContent(val content: String = "secret") : DecisionEvaluationCommand {
      override fun get(): Map<String, Any?> = emptyMap()
      override fun toString() = content
    }

    assertThatThrownBy { api.evaluateDecision(ByContent()) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("ByContent")
      .hasMessageNotContaining("secret")
  }

  @Test
  fun `a preflight check is refused`() {
    val command = spy(command()) { on { executionMode() } doReturn ExecutionMode.PREFLIGHT_CHECK }

    assertThatThrownBy { api.evaluateDecision(command) }.isInstanceOf(UnsupportedOperationException::class.java)

    verifyNoInteractions(client)
  }

  /** The engine takes a dot for a path at the latest version only, answers 404 to one it does not find, and 500 to one with two dots. */
  @ParameterizedTest
  @CsvSource("a.b,,404,true", "a.b,,500,false", "a.b.c,,500,true", "ab,,404,false", "a.b,1.0,404,false")
  fun `a failure explains how a dot is read, where that is the reason`(decisionRef: String, tag: String?, status: Int, explained: Boolean) {
    doThrow(ZenBpmException.Permanent("refused", "POST", "/", status)).whenever(client).evaluateDecision(any(), any(), anyOrNull())
    val restrictions = if (tag == null) emptyMap() else mapOf(CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG to tag)

    val failure = api.evaluateDecision(DecisionByRefEvaluationCommand(decisionRef, emptyMap(), restrictions)).exceptionNow() as ZenBpmException.Permanent

    assertThat(failure.status).isEqualTo(status)
    assertThat("the DMN file whose definitions" in failure.message.orEmpty()).isEqualTo(explained)
  }

  @Test
  fun `the meta info is empty and no error`() {
    assertThat(api.meta(api)).isNotNull()
  }

  private fun answer() {
    doReturn(RESULT).whenever(client).evaluateDecision(any(), any(), anyOrNull())
  }

  private fun command(vararg restrictions: Pair<String, String>) = DecisionByRefEvaluationCommand("discount", PAYLOAD, mapOf(*restrictions))

  private companion object {
    val PAYLOAD = mapOf("order" to 4711)
    val RESULT = DecisionResult(1, EvaluatedDecision("discount", "", DecisionType.LITERAL_EXPRESSION, "file", 2), DecisionOutput("5", JacksonVariablesConverter()))
  }
}
