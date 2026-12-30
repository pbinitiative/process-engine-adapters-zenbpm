/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.MethodOrdererContext
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.LauncherDiscoveryRequest
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.everyPage
import org.pbinitiative.zenbpm.processengineapi.adapter.testing.SharedEngine
import kotlin.reflect.KClass

/**
 * The contract suites on an engine that has run them before, with their scenarios in either order. A scenario may leave its task open, and the next one must not meet it. Beside this test they run on
 * their own, on the same engine, so each of these runs is at least a second one.
 */
internal class ContractRepetitionIT {

  @ParameterizedTest
  @ValueSource(strings = ["org.junit.jupiter.api.MethodOrderer\$MethodName", BACKWARDS, "org.junit.jupiter.api.MethodOrderer\$MethodName"])
  fun `every scenario passes again, whatever ran before, and leaves nothing active`(order: String) {
    val outcomes = run(order)

    assertThat(outcomes.map { it.toString() }).describedAs("$outcomes").hasSize(SCENARIOS).allMatch { it.endsWith("SUCCESSFUL") }
    assertThat(processes().filter { it.state == ProcessInstanceState.ACTIVE || it.state == ProcessInstanceState.FAILED }).isEmpty()
  }

  private fun processes() = PROCESSES.flatMap { process -> everyPage { SharedEngine.client.instances(InstanceFilter(bpmnProcessId = process), it) } }

  private class Outcome(val scenario: String, val result: TestExecutionResult) {
    override fun toString() = "$scenario: ${result.throwable.map { "$it " }.orElse("")}${result.status}"
  }

  private fun run(order: String): List<Outcome> {
    val outcomes = mutableListOf<Outcome>()
    LauncherFactory.create().execute(request(order), object : TestExecutionListener {
      override fun executionFinished(test: TestIdentifier, result: TestExecutionResult) {
        // A class that fails before its first scenario would not be seen otherwise.
        if (test.isTest || result.status != TestExecutionResult.Status.SUCCESSFUL) outcomes += Outcome(test.uniqueId.substringAfterLast("adapter."), result)
      }
    })
    return outcomes
  }

  private fun request(order: String): LauncherDiscoveryRequest = LauncherDiscoveryRequestBuilder.request()
    .selectors(SUITES.map { selectClass(it.java) })
    .configurationParameter(MethodOrderer.DEFAULT_ORDER_PROPERTY_NAME, order)
    .build()

  /** The scenarios by their names, the last one first. */
  internal class Backwards : MethodOrderer {
    override fun orderMethods(context: MethodOrdererContext) = context.methodDescriptors.sortByDescending { it.method.name }
  }

  private companion object {
    const val BACKWARDS = "org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract.ContractRepetitionIT\$Backwards"

    val SUITES: List<KClass<*>> = listOf(
      ExternalTaskCompatibilityIT::class, UserTaskProcessCompatibilityIT::class, UserTaskAssignmentCompatibilityIT::class,
      AlternateStartCompatibilityIT::class, MessageAndSignalCompatibilityIT::class, TimerCompatibilityIT::class,
    )

    /** Without the one that is skipped. */
    const val SCENARIOS = 10
    val PROCESSES = listOf("contract-external-task", "contract-user-task", "contract-alternate-starts", "contract-message-and-signal", "contract-timer")
  }
}
