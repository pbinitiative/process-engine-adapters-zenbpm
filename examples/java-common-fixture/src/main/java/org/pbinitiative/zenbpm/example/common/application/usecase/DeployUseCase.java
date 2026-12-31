/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.usecase;

import org.pbinitiative.zenbpm.example.common.application.port.in.DeployInPort;
import org.pbinitiative.zenbpm.example.common.application.port.out.WorkflowOutPort;
import dev.bpmcrafters.processengineapi.deploy.DeploymentInformation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

@Component
@RequiredArgsConstructor
public class DeployUseCase implements DeployInPort {

  private final WorkflowOutPort workflowOutPort;

  @Override
  public Future<DeploymentInformation> deploy() {
    return CompletableFuture.completedFuture(workflowOutPort.deploySimpleProcess());
  }
}
