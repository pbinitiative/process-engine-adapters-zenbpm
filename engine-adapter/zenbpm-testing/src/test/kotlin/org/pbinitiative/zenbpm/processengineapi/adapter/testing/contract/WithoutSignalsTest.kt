/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import dev.bpmcrafters.processengineapi.testing.contract.suite.MessageAndSignalCompatibilitySuite
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import java.nio.file.Path
import kotlin.io.path.readText

internal class WithoutSignalsTest {

  @Test
  fun `the scenario that is left out is one of the suite, which has this one besides`() {
    val scenarios = MessageAndSignalCompatibilitySuite::class.java.declaredMethods.filter { it.isAnnotationPresent(Test::class.java) }.map { it.name }

    assertThat(scenarios).containsExactlyInAnyOrder(WithoutSignals.SCENARIO, "adapter correlates a message to the waiting process")
  }

  @Test
  fun `it alone is skipped, with its reason`() {
    val skipped = mutableMapOf<String, String>()
    val run = mutableListOf<String>()
    LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request().selectors(selectClass(Scenarios::class.java)).build(), object : TestExecutionListener {
      override fun executionSkipped(test: TestIdentifier, reason: String) {
        skipped[test.displayName] = reason
      }

      override fun executionStarted(test: TestIdentifier) {
        if (test.isTest) run += test.displayName
      }
    })

    assertThat(skipped).containsExactlyEntriesOf(mapOf("${WithoutSignals.SCENARIO}()" to WithoutSignals.REASON))
    assertThat(run).containsExactly("adapter delivers a signal to the waiting process twice()")
  }

  /** The script and the runner have to mean the same scenario. */
  @Test
  fun `the script that reads the reports knows the same exclusion`() {
    val script = Path.of(System.getProperty("user.dir")).resolve("../../bin/list-skipped-tests.py").readText()

    assertThat(script).contains("'${MessageAndSignalCompatibilityIT::class.simpleName}.${WithoutSignals.SCENARIO}'")
  }

  @ExtendWith(WithoutSignals::class)
  internal class Scenarios {

    @Test
    fun `adapter delivers a signal to the waiting process`(): Unit = error("It has to be skipped.")

    @Test
    fun `adapter delivers a signal to the waiting process twice`() = Unit
  }
}
