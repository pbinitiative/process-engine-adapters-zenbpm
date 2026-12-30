/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer
import dev.bpmcrafters.processengineapi.testing.contract.fixture.MessageAndSignalFixture
import dev.bpmcrafters.processengineapi.testing.contract.suite.MessageAndSignalCompatibilitySuite
import org.junit.jupiter.api.extension.ExtendWith
import org.pbinitiative.zenbpm.processengineapi.adapter.testing.ZenBpmProcessTestInitializer

/**
 * The scenario about messages. The one about signals is skipped by [WithoutSignals].
 */
@UseProcessTestInitializer(qualifier = ZenBpmProcessTestInitializer.QUALIFIER)
@ExtendWith(WithoutSignals::class)
internal class MessageAndSignalCompatibilityIT : MessageAndSignalCompatibilitySuite() {

  override fun messageAndSignalFixture() = object : MessageAndSignalFixture {
    override fun classpathResource() = "contract/zenbpm/message-and-signal.bpmn"
    override fun definitionKey() = "contract-message-and-signal"
    override fun messageName() = "contract.continue"
    override fun correlationVariable() = "correlationKey"
    override fun correlationKey() = "customer-42"
    override fun messageCatchElementId() = "message-wait"

    // ZenBPM refuses a model with a signal catch event. The scenario about the message only needs a place to wait at behind it, which is a second message here.
    override fun signalCatchElementId() = "second-message-wait"

    // For the scenario that is left out. The model has no such signal.
    override fun signalName() = "contract.continue.signal"
    override fun endElementId() = "end"
  }
}
