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
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule
import java.math.BigDecimal
import java.time.LocalDate
import com.fasterxml.jackson.core.JsonParser as JsonParser2
import com.fasterxml.jackson.databind.DeserializationContext as DeserializationContext2
import com.fasterxml.jackson.databind.DeserializationFeature as DeserializationFeature2
import com.fasterxml.jackson.databind.JsonDeserializer as JsonDeserializer2
import com.fasterxml.jackson.databind.PropertyNamingStrategies as PropertyNamingStrategies2
import com.fasterxml.jackson.databind.SerializationFeature as SerializationFeature2
import com.fasterxml.jackson.databind.annotation.JsonDeserialize as JsonDeserialize2
import com.fasterxml.jackson.databind.json.JsonMapper as JsonMapper2
import com.fasterxml.jackson.module.kotlin.KotlinModule as KotlinModule2

/** What a converter promises, whichever Jackson the application has. */
class VariablesConvertersTest {

  enum class Jackson(val converter: VariablesConverter, val withMapperOfAnApplication: VariablesConverter, val withKotlin: VariablesConverter) {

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
      JacksonVariablesConverter(JsonMapper2.builder().addModule(KotlinModule2.Builder().build()).build()),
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
      Jackson3VariablesConverter(JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()),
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

  @ParameterizedTest
  @EnumSource
  fun `a single value is read as the type that is asked for`(jackson: Jackson) {
    with(jackson.converter) {
      assertThat(fromJson("\"a\"", String::class.java)).isEqualTo("a")
      assertThat(fromJson("20", Int::class.java)).isEqualTo(20)
      assertThat(fromJson("20", Long::class.javaObjectType)).isEqualTo(20L)
      assertThat(fromJson("0.10000000000000000001", BigDecimal::class.java)).isEqualTo("0.10000000000000000001".toBigDecimal())
      assertThat(fromJson("true", Boolean::class.java)).isEqualTo(true)
      assertThat(fromJson("""{"a":[1,null]}""", Map::class.java)).isEqualTo(mapOf("a" to listOf(1, null)))
      assertThat(fromJson("[1,2]", IntArray::class.java)).containsExactly(1, 2)
      assertThat(fromJson("\"RED\"", Plain::class.java)).isEqualTo(Plain.RED)
      assertThat(fromJson("""{"id":7,"name":"winter"}""", Offer::class.java)?.name).isEqualTo("winter")
    }
  }

  @ParameterizedTest
  @EnumSource
  fun `an application's mapper reads a single value, without a name around it`(jackson: Jackson) {
    with(jackson.withMapperOfAnApplication) {
      assertThat(fromJson("20", Int::class.java)).isEqualTo(20)
      assertThat(fromJson("""{"valid_days":14}""", Offer::class.java)?.validDays).isEqualTo(14)
      assertThat(fromJson("12.5", Any::class.java)).isEqualTo(12.5.toBigDecimal())
    }
  }

  @ParameterizedTest
  @EnumSource
  fun `a data class is read by a mapper with the module for Kotlin`(jackson: Jackson) {
    val json = """{"id":7,"name":"winter"}"""

    assertThat(jackson.withKotlin.fromJson(json, KotlinOffer::class.java)).isEqualTo(KotlinOffer(7, "winter"))
    assertThatThrownBy { jackson.withKotlin.fromJson("""{"id":7}""", KotlinOffer::class.java) }.isInstanceOf(IllegalArgumentException::class.java)
  }

  @ParameterizedTest
  @EnumSource
  fun `a value of another type is refused without a word of it`(jackson: Jackson) {
    for (json in listOf("", "\"secret\"", "{\"secret\":1}", "[\"secret\"]", "secret")) {
      assertThatThrownBy { jackson.converter.fromJson(json, Int::class.java) }.describedAs(json)
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasNoCause()
        .hasMessageContaining("int")
        .message().doesNotContain("secret")
    }
  }

  /** Jackson passes on what a deserializer throws for the value itself, and wraps it only for a property. */
  @ParameterizedTest
  @EnumSource
  fun `so is one that a deserializer of the application refuses`(jackson: Jackson) {
    for (json in listOf("\"secret\"", "[\"secret\"]")) {
      val type = if (json.startsWith("[")) Array<Day>::class.java else Day::class.java

      assertThatThrownBy { jackson.converter.fromJson(json, type) }.describedAs(json)
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasNoCause()
        .message().doesNotContain("secret")
    }
    assertThat(jackson.converter.fromJson("\"2026-12-31\"", Day::class.java)?.date).isEqualTo(LocalDate.of(2026, 12, 31))
  }

  /** What a mapper makes of a value that nearly fits is its own affair, and the two do not agree, see decision 31 in the repository's DECISIONS.md. */
  @ParameterizedTest
  @EnumSource
  fun `what nearly fits is read as each Jackson does by itself`(jackson: Jackson) {
    fun read(json: String, type: Class<*>): Any? = runCatching { jackson.converter.fromJson(json, type) }.getOrElse { "failed" }

    assertThat(read("10.5", Int::class.java)).isEqualTo(10)
    val others = listOf(
      read("""{"id":null}""", Offer::class.java).let { if (it is Offer) it.id else it },
      read("\"\"", Int::class.java),
      read("\"2026-12-30\"", LocalDate::class.java),
      read("""{"id":1,"unknown":2}""", Offer::class.java).let { if (it is Offer) it.id else it },
    )
    assertThat(others).isEqualTo(
      when (jackson) {
        Jackson.TWO -> listOf(0, 0, "failed", "failed")
        Jackson.THREE -> listOf("failed", "failed", LocalDate.of(2026, 12, 30), 1)
      }
    )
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

  enum class Plain { RED }

  /** Read by the application's own code, which fails with the text it was given. */
  @JsonDeserialize(using = DayDeserializer::class)
  @JsonDeserialize2(using = DayDeserializer2::class)
  class Day(val date: LocalDate)

  class DayDeserializer : ValueDeserializer<Day>() {
    override fun deserialize(parser: JsonParser, context: DeserializationContext) = Day(LocalDate.parse(parser.string))
  }

  class DayDeserializer2 : JsonDeserializer2<Day>() {
    override fun deserialize(parser: JsonParser2, context: DeserializationContext2) = Day(LocalDate.parse(parser.text))
  }

  class Offer {
    var id: Int = 0
    var name: String? = null
    var validDays: Int = 0
  }

  data class KotlinOffer(val id: Int, val name: String)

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
