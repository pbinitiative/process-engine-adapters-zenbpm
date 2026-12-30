/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef

internal class JacksonVariablesConverterTest {

  private val converter = JacksonVariablesConverter()

  @Test
  fun `variables survive the way there and back`() {
    val variables = mapOf("text" to "ä\"b", "int" to 1, "long" to 9007199254740993, "fraction" to 1.5, "yes" to true, "none" to null,
      "list" to listOf(1, null), "object" to mapOf("a" to null))

    assertThat(converter.fromJson(converter.toJson(variables))).isEqualTo(variables)
    assertThat(converter.toJson(emptyMap())).isEqualTo("{}")
    assertThat(converter.fromJson("null")).isEmpty()
  }

  @Test
  fun `an application's mapper writes and reads the variables, and changes nothing around them`() {
    val mapper = JsonMapper.builder()
      .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
      .defaultPropertyInclusion(JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.NON_NULL))
      .enable(SerializationFeature.WRAP_ROOT_VALUE)
      .enable(DeserializationFeature.UNWRAP_ROOT_VALUE)
      .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
      .build()
    val json = EngineJson(JacksonVariablesConverter(mapper))

    val request = json.write("bpmnProcessId" to "p", "variables" to json.variables(mapOf("myOrder" to Order("a", null), "noOrder" to null)))
    val instance = json.read(RecordedAnswers.read("instance"), ProcessInstanceRef::class.java)

    assertThat(request).isEqualTo("""{"bpmnProcessId":"p","variables":{"myOrder":{"order_id":"a"},"noOrder":null}}""")
    assertThat(instance.variables).containsEntry("amount", 12.5.toBigDecimal())
  }

  @Test
  fun `a text of any length is read, also inside an answer`() {
    val large = "x".repeat(StreamReadConstraints.DEFAULT_MAX_STRING_LEN + 1)
    val answer = RecordedAnswers.read("instance").replace("\"variables\":{", "\"variables\":{\"large\":\"$large\",")

    assertThat(converter.fromJson("""{"large":"$large"}""")["large"] == large).isTrue()
    assertThat(EngineJson(converter).read(answer, ProcessInstanceRef::class.java).variables["large"] == large).isTrue()
  }

  @Test
  fun `a value that cannot be written is refused, and names the variables`() {
    assertThatThrownBy { converter.toJson(mapOf("self" to Unwritable(), "a" to 1)) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("self, a")
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "[1]", "\"secret\"", "{\"a\":secret}", "{\"a\":\"secret"])
  fun `what is no object is refused without a word of it`(json: String) {
    assertThatThrownBy { converter.fromJson(json) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasNoCause()
      .message().doesNotContain("secret")
  }

  @Test
  fun `a single value is read as the type that is asked for`() {
    assertThat(converter.fromJson("20", Int::class.java)).isEqualTo(20)
    assertThat(converter.fromJson("""{"a":[1,null]}""", Map::class.java)).isEqualTo(mapOf("a" to listOf(1, null)))
    assertThat(converter.fromJson("\"${"x".repeat(StreamReadConstraints.DEFAULT_MAX_STRING_LEN + 1)}\"", String::class.java)).hasSizeGreaterThan(StreamReadConstraints.DEFAULT_MAX_STRING_LEN)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "\"secret\"", "{\"secret\":1}", "secret"])
  fun `a value of another type is refused without a word of it`(json: String) {
    assertThatThrownBy { converter.fromJson(json, Int::class.java) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasNoCause()
      .hasMessageContaining("int")
      .message().doesNotContain("secret")
  }

  private class Unwritable {
    @Suppress("unused")
    val self = this
  }

  @Suppress("unused")
  private class Order(val orderId: String, val note: String?)
}
