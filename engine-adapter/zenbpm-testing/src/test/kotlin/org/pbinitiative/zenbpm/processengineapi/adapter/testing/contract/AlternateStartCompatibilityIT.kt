/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer
import dev.bpmcrafters.processengineapi.testing.contract.fixture.AlternateStartFixture
import dev.bpmcrafters.processengineapi.testing.contract.suite.AlternateStartCompatibilitySuite
import org.pbinitiative.zenbpm.processengineapi.adapter.testing.ZenBpmProcessTestInitializer

@UseProcessTestInitializer(qualifier = ZenBpmProcessTestInitializer.QUALIFIER)
internal class AlternateStartCompatibilityIT : AlternateStartCompatibilitySuite() {

  override fun alternateStartFixture() = object : AlternateStartFixture {
    override fun classpathResource() = "contract/zenbpm/alternate-starts.bpmn"
    override fun definitionKey() = "contract-alternate-starts"
    override fun startMessageName() = "contract.start"
    override fun entryElementId() = "approval"
    override fun userTaskDescriptionKey() = "approval"
  }
}
