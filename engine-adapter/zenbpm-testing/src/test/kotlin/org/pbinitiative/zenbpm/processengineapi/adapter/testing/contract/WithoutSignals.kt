/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import org.junit.jupiter.api.extension.ConditionEvaluationResult
import org.junit.jupiter.api.extension.ExecutionCondition
import org.junit.jupiter.api.extension.ExtensionContext
import kotlin.jvm.optionals.getOrNull

/**
 * Skips the one contract scenario the engine cannot carry. The methods of a suite are final, so a runner cannot override one to disable it.
 *
 * The name is compared as a whole: with a part of it a new scenario could be left out unseen. `bin/list-skipped-tests.py` knows it too, and fails the build of CI for any other test that
 * is skipped.
 */
internal class WithoutSignals : ExecutionCondition {

  override fun evaluateExecutionCondition(context: ExtensionContext): ConditionEvaluationResult =
    if (context.testMethod.getOrNull()?.name == SCENARIO) ConditionEvaluationResult.disabled(REASON) else ConditionEvaluationResult.enabled("It sends no signal.")

  internal companion object {
    const val SCENARIO = "adapter delivers a signal to the waiting process"

    const val REASON = "ZenBPM has no signals, see decision 26 in the repository's DECISIONS.md and the row about signals in its GAPS.md"
  }
}
