/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.port.in;

import dev.bpmcrafters.processengineapi.deploy.DeploymentInformation;

import java.util.concurrent.Future;

public interface DeployInPort {
  Future<DeploymentInformation> deploy();
}
