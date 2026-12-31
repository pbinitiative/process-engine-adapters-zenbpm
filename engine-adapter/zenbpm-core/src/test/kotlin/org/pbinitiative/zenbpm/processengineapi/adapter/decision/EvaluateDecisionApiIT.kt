/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.decision

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.decision.DecisionByRefEvaluationCommand
import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationResult
import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.failure
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.resource
import org.pbinitiative.zenbpm.processengineapi.adapter.task.eventually
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.pbinitiative.zenbpm.processengineapi.adapter.within
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Every shape the engine gives a result, through the API. The model says which decision has which. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class EvaluateDecisionApiIT {

  class Offer {
    var id: Int = 0
    var name: String? = null
  }

  class Only {
    var only: Int = 0
  }

  private val engine = EngineUnderTest()
  private val api = EvaluateDecisionApiImpl(engine.commands)
  private val shapes = TestModel.dmn("result-shapes")

  @BeforeAll
  fun deployShapes() = deploy(shapes)

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `a table with one matching rule returns its outputs as a map`() {
    assertThat(shape("object").asSingle().asMap()).isEqualTo(mapOf("discount" to 20, "reason" to "high"))
    assertThat(shape("single").asSingle().asMap()).isEqualTo(mapOf("discount" to 20))
  }

  @Test
  fun `a single output is a value, with and without a name`() {
    assertThat(shape("single").asSingle().asType(Double::class.java)).isEqualTo(20.0)
    assertThat(shape("unnamed").asSingle().asType(Double::class.java)).isEqualTo(20.0)
    assertThat(shape("single-object").asSingle().asType(Offer::class.java)?.name).isEqualTo("winter")
  }

  /** `{"only":5}` in both, which would be an output called `only` if it came from a table with a named one. */
  @Test
  fun `an object with one value that is no named output stays an object`() {
    assertThat(shape("unnamed-object").asSingle().asType(Only::class.java)?.only).isEqualTo(5)
    assertThat(shape("expression-object").asSingle().asType(Only::class.java)?.only).isEqualTo(12)
  }

  @Test
  fun `a literal expression returns its value`() {
    assertThat(shape("value").asSingle().asType(String::class.java)).isEqualTo("a bare value")
    assertThat(shape("number").asSingle().asType(Double::class.java)).isEqualTo(1.5)
    assertThat(shape("boolean").asSingle().asType(Boolean::class.java)).isEqualTo(true)
  }

  @ParameterizedTest
  @ValueSource(strings = ["list", "ordered"])
  fun `a table whose rules all count returns a list, whose entries have the name of the output in a map only`(decision: String) {
    val outputs = shape(decision).asList()

    assertThat(outputs.map { it.asType(Double::class.java) }).containsExactly(10.0, 2.5)
    assertThat(outputs.map { it.asMap() }).containsExactly(mapOf("discount" to 10), mapOf("discount" to 2.5))
    assertThat(shape(decision, score = 5).asList().map { it.asType(Int::class.java) }).containsExactly(10)
    assertThat(shape(decision, score = 0).asList()).isEmpty()
  }

  @Test
  fun `and bare values when the output has no name`() {
    assertThat(shape("unnamed-list").asList().map { it.asType(Double::class.java) }).containsExactly(10.0, 2.5)
    assertThat(shape("unnamed-list", score = 0).asList()).isEmpty()
  }

  /** The engine answers with a list whatever the number of its entries, so nothing but `asList` fits. */
  @ParameterizedTest
  @ValueSource(strings = ["list", "ordered", "unnamed-list"])
  fun `such a table is a list also where no rule matches, and no map`(decision: String) {
    for (score in listOf(0, 5)) {
      val output = shape(decision, score).asSingle()

      assertThat(output.asType(List::class.java)).describedAs("$score").hasSize(if (score == 0) 0 else 1)
      assertThatThrownBy { output.asMap() }.describedAs("$score").isInstanceOf(IllegalStateException::class.java)
    }
  }

  @ParameterizedTest
  @ValueSource(strings = ["object", "single", "unnamed", "sum", "context", "requiring"])
  fun `where no rule matches there is no value, for a primitive type as well`(decision: String) {
    assertThat(shape(decision, score = 0).asSingle().asType(Double::class.java)).isNull()
  }

  @Test
  fun `where no rule matches there is no map, but for an aggregation, and an empty list`() {
    assertThat(shape("single", score = 0).asSingle().asMap()).isNull()
    assertThat(shape("sum", score = 0).asSingle().asMap()).isEqualTo(mapOf("discount" to null))
    assertThat(shape("single", score = 0).asList()).isEmpty()
  }

  /** Each comes from another function of the engine, and `asType` rests on their shape: an object, although no rule is named. */
  @Test
  fun `each aggregation of no rule is an object with the name of the output`() {
    for ((aggregation, value) in listOf("SUM" to null, "MIN" to null, "MAX" to null, "COUNT" to 0)) {
      val decisions = TestModel.dmn("result-shapes").with("aggregation=\"SUM\"", "aggregation=\"$aggregation\"")
      deploy(decisions)
      val output = evaluate("${decisions.id}-sum", payload = mapOf("score" to 0)).asSingle()

      assertThat(output.asMap()).describedAs(aggregation).isEqualTo(mapOf("discount" to value))
      assertThat(output.asType(Int::class.java)).describedAs(aggregation).isEqualTo(value)
    }
  }

  @Test
  fun `an aggregation is one value`() {
    assertThat(shape("sum").asSingle().asType(Double::class.java)).isEqualTo(12.5)
  }

  /** The object of the table is the value of the expression here, and nothing says that its one entry was an output. */
  @ParameterizedTest
  @ValueSource(strings = ["requiring", "context"])
  fun `the result of a table that another decision returns has its name, and asMap has it`(decision: String) {
    val output = shape(decision).asSingle()

    assertThat(output.asMap()).isEqualTo(mapOf("discount" to 20))
    assertThatThrownBy { output.asType(Int::class.java) }.isInstanceOf(IllegalStateException::class.java)
  }

  @Test
  fun `the meta is that of the decision that was asked for, and not of one it requires`() {
    val result = shape("requiring")

    assertThat(result.meta()).containsEntry("decisionDefinitionId", "${shapes.id}-requiring").containsEntry("decisionDefinitionName", "Requiring")
      .containsEntry("decisionRequirementsId", shapes.id).containsOnlyKeys(
        "decisionDefinitionId", "decisionDefinitionName", "decisionRequirementsId", "decisionRequirementsKey", "decisionInstanceKey",
      )
    assertThat(engine.requests.get("/v1/decision-instances/${result.meta()["decisionInstanceKey"]}").statusCode()).isEqualTo(200)
    assertThat(engine.requests.get("/v1/dmn-resource-definitions/${result.meta()["decisionRequirementsKey"]}").statusCode()).isEqualTo(200)
  }

  @Test
  fun `the latest version is evaluated, and with a tag the one that has it`() {
    val decisions = TestModel.dmn("result-shapes")
    deploy(decisions.with("<variable id=\"valueVariable\"", "<extensionElements><versionTag value=\"1.0\"/></extensionElements><variable id=\"valueVariable\""))
    deploy(decisions.with("a bare value", "a later value"))
    fun value(vararg restrictions: Pair<String, String>) = evaluate("${decisions.id}-value", mapOf(*restrictions)).asSingle().asType(String::class.java)

    assertThat(value()).isEqualTo("a later value")
    assertThat(value(CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG to "1.0")).isEqualTo("a bare value")
    assertThat(failure("${decisions.id}-value", mapOf(CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG to "2.0")).status).isEqualTo(404)
  }

  /** Why the adapter refuses the empty tag, and why the version is not in the meta. */
  @Test
  fun `the engine takes an empty version tag for the latest version without one, and tells the version of the file`() {
    val decisions = TestModel.dmn("result-shapes")
    val tagged = decisions.with("<variable id=\"valueVariable\"", "<extensionElements><versionTag value=\"1.0\"/></extensionElements><variable id=\"valueVariable\"").with("a bare value", "a tagged value")
    val inAnotherFile = tagged.with("id=\"${decisions.id}\"", "id=\"${decisions.id}-other\"")
    deploy(decisions)
    deploy(inAnotherFile)
    fun answer(binding: String) = engine.requests.post("/v1/decision-definitions/${decisions.id}-value/evaluate", binding).body()

    assertThat(answer("""{"bindingType":"versionTag","versionTag":""}""")).contains("a bare value")
    // the second version of the decision, in the first one of its file
    assertThat(answer("""{"bindingType":"latest"}""")).contains("a tagged value", "\"decisionDefinitionVersion\":1")
  }

  @Test
  fun `a tenant changes nothing`() {
    val evaluated = evaluate("${shapes.id}-value", mapOf(CommonRestrictions.TENANT_ID to "tenant"))

    assertThat(evaluated.asSingle().asType(String::class.java)).isEqualTo("a bare value")
    assertThat(evaluated.meta()).doesNotContainKey(CommonRestrictions.TENANT_ID)
  }

  @Test
  fun `an unknown decision is a permanent failure`() {
    val failure = failure("${shapes.id}-unknown")

    assertThat(failure.status).isEqualTo(404)
    assertThat(failure).hasMessageContaining("${shapes.id}-unknown").hasMessageNotContaining("'a.b'")
  }

  @Test
  fun `a decision can be named with its file, and one with a dot in its own id is found with a version tag only`() {
    val dotted = TestModel.dmn("result-shapes").let {
      it.with("\"${it.id}-value\"", "\"${it.id}.value\"").with("<variable id=\"valueVariable\"", "<extensionElements><versionTag value=\"1.0\"/></extensionElements><variable id=\"valueVariable\"")
    }
    deploy(dotted)

    assertThat(evaluate("${shapes.id}.${shapes.id}-value").asSingle().asType(String::class.java)).isEqualTo("a bare value")
    assertThat(evaluate("${dotted.id}.value", mapOf(CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG to "1.0")).asSingle().asType(String::class.java)).isEqualTo("a bare value")
    assertThat(failure("${dotted.id}.value").status to failure("${dotted.id}.value").message.orEmpty().contains("with a version tag only")).isEqualTo(404 to true)
    assertThat(failure("${dotted.id}.${dotted.id}.value").status to failure("${dotted.id}.${dotted.id}.value").message.orEmpty().contains("with a version tag only")).isEqualTo(500 to true)
  }

  /** Each of these files deploys, and only the evaluation says what is wrong. */
  @ParameterizedTest
  @CsvSource(
    delimiter = '|', quoteCharacter = '`', value = [
      "single   | hitPolicy=\"FIRST\"                       | hitPolicy=\"PRIORITY\"         | 500 | priority hit policy is not supported",
      "single   | hitPolicy=\"FIRST\"                       | hitPolicy=\"OUTPUT ORDER\"     | 500 | output order hit policy is not supported",
      "ordered  | hitPolicy=\"RULE ORDER\"                  | hitPolicy=\"UNIQUE\"           | 500 | multiple rules matched",
      "object   | name=\"reason\"                           | name=\"discount\"              | 500 | unique names",
      "number   | score / 8                               | score /                      | 500 | failed to evaluate",
      "number   | <variable id=\"numberVariable\" name=\"number\"/> | ``                     | 500 | no result variable",
      "requiring| #result-shapes-single                   | #nowhere                     | 404 | nowhere",
    ]
  )
  fun `what the engine cannot evaluate deploys, and fails with the reason`(decision: String, old: String, new: String, status: Int, reason: String) {
    val original = TestModel.dmn("result-shapes")
    val broken = original.with(old.replace("result-shapes", original.id), new)
    deploy(broken)

    val failure = failure("${broken.id}-$decision", payload = mapOf("score" to 12))

    assertThat(failure.status).isEqualTo(status)
    assertThat(failure).hasMessageContaining(reason)
  }

  /** The model asks for twice the score. The engine reads the file as if the function were not there, and FEEL makes nothing of an unknown one. */
  @Test
  fun `a business knowledge model is left out, and a decision that calls it returns nothing and does not fail`() {
    val knowledge = "<businessKnowledgeModel id=\"twice\" name=\"twice\"><variable id=\"twiceVariable\" name=\"twice\"/><encapsulatedLogic id=\"twiceLogic\"><formalParameter id=\"twiceParameter\" name=\"n\"/>" +
      "<literalExpression id=\"twiceExpression\"><text>n * 2</text></literalExpression></encapsulatedLogic></businessKnowledgeModel>"
    val decisions = TestModel.dmn("result-shapes").let {
      it.with("score / 8", "twice(score)").with("<decision id=\"${it.id}-number\"", "$knowledge<decision id=\"${it.id}-number\"")
        .with("<literalExpression id=\"numberExpression\"", "<knowledgeRequirement id=\"twiceRequired\"><requiredKnowledge href=\"#twice\"/></knowledgeRequirement><literalExpression id=\"numberExpression\"")
    }
    deploy(decisions)

    assertThat(evaluate("${decisions.id}-number", payload = mapOf("score" to 12)).asSingle().asType(Double::class.java)).isNull()
  }

  /** Said in the logs of the repository, because an application that logs the failure logs its data. */
  @Test
  fun `the engine quotes the variables when an expression cannot be evaluated, also those it does not need`() {
    val broken = TestModel.dmn("result-shapes").with("score / 8", "score /")
    deploy(broken)

    assertThat(failure("${broken.id}-number", payload = mapOf("score" to 12, "account" to "a secret"))).hasMessageContaining("a secret")
  }

  /** The engine compares nothing with nothing, so no rule matches. */
  @Test
  fun `a variable that is missing is no failure, unless the model says that it is required`() {
    val required = TestModel.dmn("result-shapes").let {
      it.with("<decision id=\"${it.id}-object\"", "<inputData id=\"scoreInput\" name=\"score\"><variable id=\"scoreVariable\" name=\"score\"/></inputData><decision id=\"${it.id}-object\"")
        .with("<decisionTable id=\"singleTable\"", "<informationRequirement id=\"singleScoreRequired\"><requiredInput href=\"#scoreInput\"/></informationRequirement><decisionTable id=\"singleTable\"")
    }
    deploy(required)

    assertThat(evaluate("${shapes.id}-single", payload = emptyMap()).asSingle().asMap()).isNull()
    assertThat(evaluate("${required.id}-single", payload = mapOf("score" to null)).asSingle().asMap()).isNull()
    assertThat(failure("${required.id}-single", payload = emptyMap())).hasMessageContaining("required input missing for score")
  }

  @Test
  fun `a date is an object with the inside of a library, and a text only when the model makes one of it`() {
    val date = shape("date").asSingle()

    assertThatThrownBy { date.asType(LocalDate::class.java) }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("is an object")
    assertThat(date.asMap()).containsEntry("isLuxonDateTime", true)
    assertThat(shape("date-text").asSingle().asType(String::class.java)).isEqualTo("2026-12-30")
  }

  @Test
  fun `a whole number above two to the fifty-third comes back rounded`() {
    val exact = 9007199254740993
    val echo = TestModel.dmn("result-shapes").with("score / 8", "score")
    deploy(echo)

    assertThat(evaluate("${echo.id}-number", payload = mapOf("score" to exact)).asSingle().asType(Long::class.java)).isEqualTo(exact - 1)
  }

  @Test
  fun `an evaluation with more than four mebibytes is answered 500`() {
    assertThat(failure("${shapes.id}-value", payload = mapOf("large" to "x".repeat(4 * 1024 * 1024))).status).isEqualTo(500)
  }

  @Test
  fun `an evaluation whose answer is lost is repeated, and leaves one more row in the history`() {
    val decisions = TestModel.dmn("result-shapes")
    deploy(decisions)
    TcpRelay.to(ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")).use { relay ->
      EngineUnderTest("http://${relay.address}", requestTimeout = Duration.ofSeconds(1)).use { behindRelay ->
        relay.swallowAnswers(true)
        val future = EvaluateDecisionApiImpl(behindRelay.commands).evaluateDecision(DecisionByRefEvaluationCommand("${decisions.id}-value", emptyMap(), emptyMap()))
        eventually { evaluations(decisions) > 0 }
        assertThat(future).isNotDone()
        relay.swallowAnswers(false)

        assertThat(future.get(1, TimeUnit.MINUTES).asSingle().asType(String::class.java)).isEqualTo("a bare value")
        assertThat(evaluations(decisions)).isGreaterThan(1)
      }
    }
  }

  private fun evaluations(decisions: TestModel): Int {
    val answer = engine.requests.get("/v1/decision-instances?dmnResourceDefinitionId=${decisions.id}").body()
    return checkNotNull(Regex("\"totalCount\":(\\d+)}$").find(answer.trim())) { answer }.groupValues[1].toInt()
  }

  private fun shape(decision: String, score: Int = 12): DecisionEvaluationResult = evaluate("${shapes.id}-$decision", payload = mapOf("score" to score))

  private fun evaluate(decision: String, restrictions: Map<String, String> = emptyMap(), payload: Map<String, Any?> = emptyMap()): DecisionEvaluationResult =
    api.evaluateDecision(DecisionByRefEvaluationCommand(decision, payload, restrictions)).within()

  private fun failure(decision: String, restrictions: Map<String, String> = emptyMap(), payload: Map<String, Any?> = emptyMap()): ZenBpmException.Permanent =
    api.evaluateDecision(DecisionByRefEvaluationCommand(decision, payload, restrictions)).failure() as ZenBpmException.Permanent

  private fun deploy(decisions: TestModel) {
    DeploymentApiImpl(engine.commands).deploy(DeployBundleCommand(listOf(decisions.resource("${decisions.id}.dmn")))).within()
  }
}
