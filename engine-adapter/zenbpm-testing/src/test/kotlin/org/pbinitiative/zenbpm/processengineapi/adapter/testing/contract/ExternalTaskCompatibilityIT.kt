/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer
import dev.bpmcrafters.processengineapi.testing.contract.fixture.ExternalTaskProcessFixture
import dev.bpmcrafters.processengineapi.testing.contract.suite.ExternalTaskCompatibilitySuite
import org.pbinitiative.zenbpm.processengineapi.adapter.testing.ZenBpmProcessTestInitializer

@UseProcessTestInitializer(qualifier = ZenBpmProcessTestInitializer.QUALIFIER)
internal class ExternalTaskCompatibilityIT : ExternalTaskCompatibilitySuite() {

  override fun externalTaskProcessFixture() = object : ExternalTaskProcessFixture {
    override fun classpathResource() = "contract/zenbpm/external-task.bpmn"
    override fun definitionKey() = "contract-external-task"
    override fun externalTaskDescriptionKey() = "contract-worker"
    override fun endElementId() = "end"
    override fun bpmnErrorCode() = "CONTRACT_BUSINESS_ERROR"
    override fun bpmnErrorEndElementId() = "error-end"
  }
}
