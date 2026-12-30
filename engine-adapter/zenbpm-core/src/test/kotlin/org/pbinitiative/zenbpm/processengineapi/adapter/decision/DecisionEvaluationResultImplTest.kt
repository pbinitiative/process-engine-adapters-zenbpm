/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.decision

import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.JacksonVariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.VariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionOutput
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.EvaluatedDecision

/** The shapes are those `EvaluateDecisionApiIT` gets from the engine. */
internal class DecisionEvaluationResultImplTest {

  class Offer {
    var id: Int = 0
    var name: String? = null
  }

  class Only {
    var only: Int = 0
  }

  @Test
  fun `the single output of a table is its value for asType, and has its name in asMap`() {
    val output = table("""{"discount":20}""", "discount").asSingle()

    assertThat(output.asType(Int::class.java)).isEqualTo(20)
    assertThat(output.asType(Any::class.java)).isEqualTo(20)
    assertThat(output.asMap()).isEqualTo(mapOf("discount" to 20))
  }

  @Test
  fun `that holds for a value of any shape`() {
    val offer = table("""{"offer":{"id":7,"name":"winter"}}""", "offer").asSingle().asType(Offer::class.java)

    assertThat(offer?.id to offer?.name).isEqualTo(7 to "winter")
    assertThat(table("""{"tags":["a","b"]}""", "tags").asSingle().asType(List::class.java)).isEqualTo(listOf("a", "b"))
    assertThat(table("""{"offer":{"only":5}}""", "offer").asSingle().asType(Only::class.java)?.only).isEqualTo(5)
  }

  @Test
  fun `several outputs are one object`() {
    val output = table("""{"id":7,"name":"winter"}""", "id", "name").asSingle()

    assertThat(output.asType(Offer::class.java)?.name).isEqualTo("winter")
    assertThat(output.asMap()).isEqualTo(mapOf("id" to 7, "name" to "winter"))
    assertThatThrownBy { output.asType(Int::class.java) }.isInstanceOf(IllegalStateException::class.java)
  }

  /** An object with one value looks the same in all of these. Only the first is an output with its name. */
  @Test
  fun `an object with one value is taken apart only when it is the named output of a table`() {
    val json = """{"only":5}"""

    assertThat(table(json, "only").asSingle().asType(Int::class.java)).isEqualTo(5)
    val whole = listOf(table(json, "")) + listOf(DecisionType.LITERAL_EXPRESSION, DecisionType.CONTEXT, DecisionType.UNKNOWN).map { result(json, it) }
    assertThat(whole).allSatisfy {
      assertThat(it.asSingle().asType(Only::class.java)?.only).isEqualTo(5)
      assertThat(it.asSingle().asMap()).isEqualTo(mapOf("only" to 5))
      assertThatThrownBy { it.asSingle().asType(Int::class.java) }.isInstanceOf(IllegalStateException::class.java)
    }
  }

  @Test
  fun `a bare text, number and boolean are values and no maps`() {
    fun value(json: String, type: Class<*>): Any? {
      val output = result(json, DecisionType.LITERAL_EXPRESSION).asSingle()
      assertThatThrownBy { output.asMap() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("Use asType()")
      return output.asType(type)
    }

    assertThat(value("\"a\"", String::class.java)).isEqualTo("a")
    assertThat(value("10.5", Double::class.java)).isEqualTo(10.5)
    assertThat(value("12", Long::class.javaObjectType)).isEqualTo(12L)
    assertThat(value("true", Boolean::class.java)).isEqualTo(true)
  }

  /** Without a look at it first the mapper would make 0 and false of it, for `Double::class.java` is a primitive type. */
  @ParameterizedTest
  @EnumSource(DecisionType::class)
  fun `null is no result, for a primitive type as well`(type: DecisionType) {
    val nothing = result("null", type)

    for (wanted in listOf(Double::class.java, Int::class.java, Boolean::class.java, String::class.java, Offer::class.java, Map::class.java)) {
      assertThat(nothing.asSingle().asType(wanted)).describedAs("$wanted").isNull()
    }
    assertThat(nothing.asSingle().asMap()).isNull()
    assertThat(nothing.asList()).isEmpty()
  }

  @Test
  fun `so is a single output that is null, and an entry of a list`() {
    val output = table("""{"discount":null}""", "discount").asSingle()
    val entries = table("""[{"discount":null},{"discount":1}]""", "discount").asList()
    val unnamed = table("[null,1]", "").asList()

    assertThat(output.asType(Double::class.java)).isNull()
    assertThat(output.asMap()).isEqualTo(mapOf("discount" to null))
    for (list in listOf(entries, unnamed)) assertThat(list.map { it.asType(Int::class.java) }).containsExactly(null, 1)
    assertThat(unnamed.first().asMap()).isNull()
  }

  /** `SUM`, `MIN` and `MAX` give `null` then, and `COUNT` gives 0. The engine names the outputs of the rules that matched, and none did. */
  @Test
  fun `an aggregation that no rule matched is the named output all the same`() {
    assertThat(result("""{"discount":null}""", DecisionType.DECISION_TABLE).asSingle().asType(Double::class.java)).isNull()
    assertThat(result("""{"discount":0}""", DecisionType.DECISION_TABLE).asSingle().asType(Double::class.java)).isEqualTo(0.0)
  }

  @Test
  fun `a list has one output for each entry, each like a single one`() {
    val named = table("""[{"discount":10},{"discount":2.5}]""", "discount").asList()
    val several = table("""[{"id":7,"name":"winter"},{"id":8,"name":"summer"}]""", "id", "name").asList()

    assertThat(named.map { it.asType(Double::class.java) }).containsExactly(10.0, 2.5)
    assertThat(named.map { it.asMap() }).containsExactly(mapOf("discount" to 10), mapOf("discount" to 2.5))
    assertThat(table("[10,2.5]", "").asList().map { it.asType(Double::class.java) }).containsExactly(10.0, 2.5)
    assertThat(table("""["a","b"]""", "").asList().map { it.asType(String::class.java) }).containsExactly("a", "b")
    assertThat(table("[true]", "").asList().map { it.asType(Boolean::class.java) }).containsExactly(true)
    assertThat(table("""[{"only":5}]""", "").asList().map { it.asType(Only::class.java)?.only }).containsExactly(5)
    assertThat(several.map { it.asType(Offer::class.java)?.id }).containsExactly(7, 8)
    assertThat(result("[]", DecisionType.DECISION_TABLE).asList()).isEmpty()
  }

  @Test
  fun `a list as a single output is the whole list`() {
    val one = table("""[{"discount":10}]""", "discount").asSingle()

    assertThat(one.asType(List::class.java)).isEqualTo(listOf(mapOf("discount" to 10)))
    assertThatThrownBy { one.asType(Int::class.java) }.isInstanceOf(IllegalStateException::class.java)
    assertThatThrownBy { one.asMap() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("a list")
  }

  @ParameterizedTest
  @ValueSource(strings = ["{\"a\":1}", "{}", "10", "\"[1]\"", "false"])
  fun `what is no list is none`(json: String) {
    assertThatThrownBy { table(json, "a").asList() }.isInstanceOf(IllegalStateException::class.java).hasMessageContainingAll("'d'", "no list")
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '`', value = [
    "\"secret\"|a text|converted", "4711|a number|converted", "{\"a\":\"secret\",\"b\":4711}|an object|converted", "[\"secret\"]|a list|converted",
    "{\"named\":\"secret\"}|a text|asMap()",
  ])
  fun `a failure says the shape and the type and nothing of the value`(json: String, shape: String, hint: String) {
    val failure = runCatching { table(json, "named").asSingle().asType(Offer::class.java) }.exceptionOrNull()

    assertThat(failure).isInstanceOf(IllegalStateException::class.java).hasMessageContainingAll("'d'", "is $shape,", Offer::class.java.name, hint)
    assertThat(generateSequence(failure) { it.cause }.joinToString { "$it" }).doesNotContain("secret", "4711")
  }

  @Test
  fun `a converter that cannot read an object makes asMap fail like asType`() {
    val converter = object : VariablesConverter by JacksonVariablesConverter() {
      override fun fromJson(json: String): Map<String, Any?> = throw IllegalArgumentException("too long")
    }

    assertThatThrownBy { result("{}", DecisionType.CONTEXT, converter).asSingle().asMap() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("too long")
  }

  @Test
  fun `the meta has what the engine says, and no key without a value`() {
    val evaluated = EvaluatedDecision("d", "Discount", DecisionType.CONTEXT, "file", 12)
    fun meta(decision: EvaluatedDecision) = DecisionEvaluationResultImpl(DecisionResult(34, decision, DecisionOutput("1", JacksonVariablesConverter()))).meta()

    assertThat(meta(evaluated)).isEqualTo(
      mapOf(
        "decisionDefinitionId" to "d", "decisionDefinitionName" to "Discount", "decisionRequirementsId" to "file", "decisionRequirementsKey" to "12",
        "decisionInstanceKey" to "34",
      )
    )
    assertThat(meta(evaluated.copy(name = ""))).hasSize(4).doesNotContainKey("decisionDefinitionName")
  }

  private fun table(json: String, vararg outputs: String) = result(json, DecisionType.DECISION_TABLE, outputNames = outputs.toList())

  private fun result(
    json: String,
    type: DecisionType,
    converter: VariablesConverter = JacksonVariablesConverter(),
    outputNames: List<String>? = null,
  ): DecisionEvaluationResult = DecisionEvaluationResultImpl(DecisionResult(1, EvaluatedDecision("d", "", type, "file", 2, outputNames), DecisionOutput(json, converter)))
}
