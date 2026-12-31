/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.nio.charset.CharacterCodingException
import javax.xml.stream.XMLStreamException

internal class DmnDecisionsTest {

  @Test
  fun `the decisions of a file, in their order`() {
    val shapes = TestModel.dmn("result-shapes")

    assertThat(dmnDecisions(shapes.content).map { it.id }).startsWith("${shapes.id}-object", "${shapes.id}-list", "${shapes.id}-value")
  }

  @Test
  fun `only a child of the root element is a decision, and an empty id is none`() {
    assertThat(decisions("<x><decision id='no'/></x><decision id='d'><decision id='no'/></decision><decisionService id='no'/><decision id=''/><decision/>"))
      .containsExactly(DmnDecision("d"), DmnDecision(null), DmnDecision(null))
  }

  @Test
  fun `the prefix does not matter, nor whether it is declared`() {
    assertThat(dmnDecisions("<dmn:definitions><dmn:decision id='d'/><decision id='e'/></dmn:definitions>".encodeToByteArray())).containsExactly(DmnDecision("d"), DmnDecision("e"))
  }

  @Test
  fun `a decision has the decisions it requires, and no input data, no knowledge and nothing of the others`() {
    val file = "<decision id='d'>${requires("a")}<informationRequirement><requiredInput href='#i'/></informationRequirement><informationRequirement><requiredDecision/></informationRequirement>${requires("b")}" +
      "<authorityRequirement><requiredDecision href='#no'/></authorityRequirement></decision>" +
      "<knowledgeSource id='k'>${requires("no")}</knowledgeSource><decision id='e'><x><requiredDecision href='#no'/></x></decision>"

    assertThat(decisions(file)).containsExactly(DmnDecision("d", listOf("a", "b")), DmnDecision("e"))
  }

  @Test
  fun `a file that is not well-formed, or no UTF-8, is an error`() {
    assertThatThrownBy { dmnDecisions("<a/><b/>".encodeToByteArray()) }.isInstanceOf(XMLStreamException::class.java)
    assertThatThrownBy { dmnDecisions(byteArrayOf(0xff.toByte())) }.isInstanceOf(CharacterCodingException::class.java)
  }

  /** Each pair is a decision and one it requires. */
  @ParameterizedTest
  @CsvSource(
    "'', ''",
    "a>b b>c a>c, ''",
    "a>elsewhere, ''",
    "a>a, a",
    "a>b b>a, a b",
    "a>b b>c c>a, a b c",
    "before>a a>b b>a b>behind behind>last, a b",
  )
  fun `the decisions that require themselves`(requirements: String, expected: String) {
    val pairs = requirements.split(" ").filter { it.isNotEmpty() }.map { it.substringBefore('>') to it.substringAfter('>') }
    val decisions = (pairs.map { it.first } + "last").distinct().map { id -> DmnDecision(id, pairs.filter { it.first == id }.map { it.second }) }

    assertThat(decisions.requiringThemselves()).containsExactlyElementsOf(expected.split(" ").filter { it.isNotEmpty() })
  }

  private fun requires(id: String) = "<informationRequirement><requiredDecision href='#$id'/></informationRequirement>"

  private fun decisions(content: String) = dmnDecisions("<definitions>$content</definitions>".encodeToByteArray())
}
