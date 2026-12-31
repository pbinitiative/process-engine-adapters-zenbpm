/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.usecase;

import org.pbinitiative.zenbpm.example.common.application.port.in.CorrelateSecondMessageInPort;
import org.pbinitiative.zenbpm.example.common.application.port.out.WorkflowOutPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@RequiredArgsConstructor
@Component
public class CorrelateSecondMessageUseCase implements CorrelateSecondMessageInPort {

  private final WorkflowOutPort workflowOutPort;

  @Override
  public Future<Void> correlateSecondMessage(String correlationValue, String variableValue) {
    CompletableFuture<Void> completableFuture = new CompletableFuture<>();
    Executors.newCachedThreadPool().submit(() -> {
      try {
        workflowOutPort.correlateSecondMessage(correlationValue, variableValue);
        completableFuture.complete(null);
      } catch (Exception e) {
        completableFuture.completeExceptionally(e);
      }
    });
    return completableFuture;
  }

}
