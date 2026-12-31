/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.decision.DecisionByRefEvaluationCommand
import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationResult
import dev.bpmcrafters.processengineapi.decision.EvaluateDecisionApi
import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.deploy.NamedResource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.springframework.beans.factory.getBean
import java.util.concurrent.TimeUnit

/** Decisions in an application, with nothing but the beans of the Process Engine API and a class of the application's own for the result. */
class DecisionsIT {

  data class Discount(val discount: Int, val reason: String)

  @Test
  fun `an application deploys a table and evaluates it`() {
    val decisions = TestModel.dmn("result-shapes")
    ApplicationOfTheTest.start("service-tasks.delivery-strategy=CUSTOM", "user-tasks.delivery-strategy=DISABLED").use { application ->
      application.getBean<DeploymentApi>().deploy(DeployBundleCommand(listOf(NamedResource("discounts.dmn", decisions.content.inputStream())))).get(30, TimeUnit.SECONDS)
      fun evaluate(decision: String, score: Int): DecisionEvaluationResult = application.getBean<EvaluateDecisionApi>()
        .evaluateDecision(DecisionByRefEvaluationCommand("${decisions.id}-$decision", mapOf("score" to score), emptyMap())).get(30, TimeUnit.SECONDS)

      assertThat(evaluate("object", 12).asSingle().asType(Discount::class.java)).isEqualTo(Discount(20, "high"))
      assertThat(evaluate("single", 12).asSingle().asType(Double::class.java) ?: NO_DISCOUNT).isEqualTo(20.0)
      assertThat(evaluate("single", 2).asSingle().asType(Double::class.java) ?: NO_DISCOUNT).isEqualTo(NO_DISCOUNT)
      assertThat(evaluate("list", 12).asList().map { it.asType(Double::class.java) }).containsExactly(10.0, 2.5)
    }
  }

  private companion object {
    const val NO_DISCOUNT = -1.0
  }
}
