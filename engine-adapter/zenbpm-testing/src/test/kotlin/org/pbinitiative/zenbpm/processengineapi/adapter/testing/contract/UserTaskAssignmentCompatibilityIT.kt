/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing.contract

import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer
import dev.bpmcrafters.processengineapi.testing.contract.fixture.UserTaskAssignmentFixture
import dev.bpmcrafters.processengineapi.testing.contract.suite.UserTaskAssignmentCompatibilitySuite
import org.pbinitiative.zenbpm.processengineapi.adapter.testing.ZenBpmProcessTestInitializer

@UseProcessTestInitializer(qualifier = ZenBpmProcessTestInitializer.QUALIFIER)
internal class UserTaskAssignmentCompatibilityIT : UserTaskAssignmentCompatibilitySuite() {

  override fun userTaskAssignmentFixture() = object : UserTaskAssignmentFixture {
    override fun classpathResource() = "contract/zenbpm/user-task.bpmn"
    override fun definitionKey() = "contract-user-task"
    override fun userTaskDescriptionKey() = "approval"
    override fun initialAssignee() = "gonzo"
    override fun assignee() = "kermit"
    override fun assigneeMetadataKey() = "assignee"
  }
}
