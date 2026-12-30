/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import com.fasterxml.jackson.annotation.JsonInclude
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.JacksonVariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.VariablesConverter
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import com.fasterxml.jackson.databind.DeserializationFeature as DeserializationFeature2
import com.fasterxml.jackson.databind.PropertyNamingStrategies as PropertyNamingStrategies2
import com.fasterxml.jackson.databind.SerializationFeature as SerializationFeature2
import com.fasterxml.jackson.databind.json.JsonMapper as JsonMapper2

/** What a converter promises, whichever Jackson the application has. */
class VariablesConvertersTest {

  enum class Jackson(val converter: VariablesConverter, val withMapperOfAnApplication: VariablesConverter) {

    TWO(
      JacksonVariablesConverter(),
      JacksonVariablesConverter(
        JsonMapper2.builder()
          .propertyNamingStrategy(PropertyNamingStrategies2.SNAKE_CASE)
          .defaultPropertyInclusion(JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.NON_NULL))
          .enable(SerializationFeature2.WRAP_ROOT_VALUE)
          .enable(DeserializationFeature2.UNWRAP_ROOT_VALUE)
          .enable(DeserializationFeature2.USE_BIG_DECIMAL_FOR_FLOATS)
          .build()
      ),
    ),
    THREE(
      Jackson3VariablesConverter(JsonMapper()),
      Jackson3VariablesConverter(
        JsonMapper.builder()
          .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .changeDefaultPropertyInclusion { JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.NON_NULL) }
          .enable(SerializationFeature.WRAP_ROOT_VALUE)
          .enable(DeserializationFeature.UNWRAP_ROOT_VALUE)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .build()
      ),
    ),
  }

  @ParameterizedTest
  @EnumSource
  fun `variables survive the way there and back`(jackson: Jackson) {
    val variables = mapOf("text" to "ä\"b", "int" to 1, "long" to 9007199254740993, "fraction" to 1.5, "yes" to true, "none" to null,
      "list" to listOf(1, null), "object" to mapOf("a" to null))

    with(jackson.converter) {
      assertThat(fromJson(toJson(variables))).isEqualTo(variables)
      assertThat(toJson(emptyMap())).isEqualTo("{}")
      assertThat(fromJson("null")).isEmpty()
    }
  }

  @ParameterizedTest
  @EnumSource
  fun `an application's mapper decides about the values, and leaves out no variable`(jackson: Jackson) {
    with(jackson.withMapperOfAnApplication) {
      assertThat(toJson(mapOf("myOrder" to Order("a", null), "noOrder" to null))).isEqualTo("""{"myOrder":{"order_id":"a"},"noOrder":null}""")
      assertThat(fromJson("""{"amount":12.5}""")).isEqualTo(mapOf("amount" to 12.5.toBigDecimal()))
    }
  }

  @ParameterizedTest
  @EnumSource
  fun `a value that cannot be written is refused, and names the variables`(jackson: Jackson) {
    assertThatThrownBy { jackson.converter.toJson(mapOf("self" to Unwritable(), "a" to 1)) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("self, a")
  }

  @ParameterizedTest
  @EnumSource
  fun `what is no object is refused without a word of it`(jackson: Jackson) {
    for (json in listOf("", "[1]", "\"secret\"", "{\"a\":secret}", "{\"a\":\"secret")) {
      assertThatThrownBy { jackson.converter.fromJson(json) }.describedAs(json)
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasNoCause()
        .message().doesNotContain("secret")
    }
  }

  /** Where the two differ without any setting, see decision 31 in the repository's DECISIONS.md. */
  @ParameterizedTest
  @EnumSource
  fun `a date and an enum are written as each Jackson does by itself`(jackson: Jackson) {
    val date = runCatching { jackson.converter.toJson(mapOf("day" to LocalDate.of(2026, 12, 30))) }
    val enum = jackson.converter.toJson(mapOf("colour" to Colour.RED))

    when (jackson) {
      Jackson.TWO -> {
        assertThat(date.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(enum).isEqualTo("""{"colour":"RED"}""")
      }
      Jackson.THREE -> {
        assertThat(date.getOrThrow()).isEqualTo("""{"day":"2026-12-30"}""")
        assertThat(enum).isEqualTo("""{"colour":"red"}""")
      }
    }
  }

  private enum class Colour {
    RED;

    override fun toString() = "red"
  }

  private class Unwritable {
    @Suppress("unused")
    val self = this
  }

  @Suppress("unused")
  private class Order(val orderId: String, val note: String?)
}
