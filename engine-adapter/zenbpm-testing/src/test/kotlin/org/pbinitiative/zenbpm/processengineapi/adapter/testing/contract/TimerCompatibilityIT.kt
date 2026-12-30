/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer
import dev.bpmcrafters.processengineapi.testing.contract.fixture.TimerProcessFixture
import dev.bpmcrafters.processengineapi.testing.contract.suite.TimerCompatibilitySuite
import org.pbinitiative.zenbpm.processengineapi.adapter.testing.ZenBpmProcessTestInitializer

/** It moves the timers of the shared engine, so it must not run in parallel with another test, see decision 33 in the repository's DECISIONS.md. */
@UseProcessTestInitializer(qualifier = ZenBpmProcessTestInitializer.QUALIFIER)
internal class TimerCompatibilityIT : TimerCompatibilitySuite() {

  override fun timerProcessFixture() = object : TimerProcessFixture {
    override fun classpathResource() = "contract/zenbpm/timer.bpmn"
    override fun definitionKey() = "contract-timer"
    override fun timerElementId() = "timer-wait"
    override fun userTaskDescriptionKey() = "approval"
  }
}
