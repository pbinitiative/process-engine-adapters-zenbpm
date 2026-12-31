/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.usecase;

import org.pbinitiative.zenbpm.example.common.application.port.in.StartProcessInstanceInPort;
import org.pbinitiative.zenbpm.example.common.application.port.out.WorkflowOutPort;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;


@Component
@RequiredArgsConstructor
public class StartProcessInstanceUseCase implements StartProcessInstanceInPort {

  private final WorkflowOutPort workflowOutPort;

  @Override
  public Future<String> startNew(String value, Integer intValue) {
    CompletableFuture<String> completableFuture = new CompletableFuture<>();
    Executors.newCachedThreadPool().submit(() -> {
      try {
        val instanceId = workflowOutPort.startSimpleProcess(value, intValue);
        completableFuture.complete(instanceId);
      } catch (Exception e) {
        completableFuture.completeExceptionally(e);
      }
    });
    return completableFuture;
  }
}
