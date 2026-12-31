/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.usecase;

import org.pbinitiative.zenbpm.example.common.application.port.out.UserTaskOutPort;
import org.pbinitiative.zenbpm.example.common.application.port.in.PerformUserTaskInPort;
import dev.bpmcrafters.processengineapi.task.TaskInformation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@Component
@RequiredArgsConstructor
@Slf4j
public class PerformUserTaskUseCase implements PerformUserTaskInPort {

  private final UserTaskOutPort userTaskPort;

  @Override
  public Future<List<TaskInformation>> getUserTasks() {
    log.info("Retrieving tasks");
    return CompletableFuture.completedFuture(userTaskPort.getAllTasks());
  }

  @Override
  public Future<Void> complete(String taskId, String value) {
    log.info("Completing task {}", taskId);
    CompletableFuture<Void> completableFuture = new CompletableFuture<>();
    Executors.newCachedThreadPool().submit(() -> {
      try {
        userTaskPort.complete(taskId, value);
        completableFuture.complete(null); // FIXME -> Chain futures
      } catch (Exception e) {
        completableFuture.completeExceptionally(e);
      }
    });
    return completableFuture;
  }

  @Override
  public Future<Void> completeWithError(String taskId, String value) {
    log.info("Completing task {} with error", taskId);
    CompletableFuture<Void> completableFuture = new CompletableFuture<>();
    Executors.newCachedThreadPool().submit(() -> {
      try {
        userTaskPort.completeWithError(taskId, value);
        completableFuture.complete(null); // FIXME -> Chain futures
      } catch (Exception e) {
        completableFuture.completeExceptionally(e);
      }
    });
    return completableFuture;
  }
}
