/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionOutput
import java.math.BigDecimal

internal class DecisionOutputTest {

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '`', value = [
    "{\"a\":1}|an object", " [1]|a list", "\"null\"|a text", "\"\"|a text", "true|a boolean", "false|a boolean", "null|null", "-1|a number", "0.5|a number",
  ])
  fun `it says what it is and not what it has`(json: String, shape: String) {
    val output = output(json)

    assertThat(output).hasToString(shape)
    assertThat(output.isNull).isEqualTo(shape == "null")
    assertThat(output.entries() != null).isEqualTo(shape == "a list")
    assertThat(output.asMap() != null).isEqualTo(shape == "an object")
  }

  @Test
  fun `the entries of a list are what the engine sent, whatever they are`() {
    val entries = output("""[{"a":[1,{"b":2}]},[1,2],"a,b",null,0.10000000000000000001,true]""").entries().orEmpty()

    assertThat(entries.map { "$it" }).containsExactly("an object", "a list", "a text", "null", "a number", "a boolean")
    assertThat(entries[0].asMap()).isEqualTo(mapOf("a" to listOf(1, mapOf("b" to 2))))
    assertThat(entries[4].convertTo(BigDecimal::class.java)).isEqualTo("0.10000000000000000001".toBigDecimal())
    assertThat(output("[]").entries()).isEmpty()
  }

  @Test
  fun `only an object with one value has an only value`() {
    assertThat(output("""{"a":{"b":1}}""").onlyValue()?.asMap()).isEqualTo(mapOf("b" to 1))
    assertThat(output("""{"a":null}""").onlyValue()?.isNull).isTrue()
    for (other in listOf("{}", """{"a":1,"b":2}""", "[1]", "1")) assertThat(output(other).onlyValue()).describedAs(other).isNull()
  }

  @Test
  fun `the converter is not asked for null`() {
    assertThat(output("null").convertTo(Double::class.java)).isNull()
    assertThat(output("0").convertTo(Double::class.java)).isEqualTo(0.0)
  }

  private fun output(json: String) = DecisionOutput(json, JacksonVariablesConverter())
}
