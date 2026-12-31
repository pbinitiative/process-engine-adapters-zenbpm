/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.adapter.in.rest;

import org.pbinitiative.zenbpm.example.common.application.port.in.CorrelateInPort;
import org.pbinitiative.zenbpm.example.common.application.port.in.CorrelateSecondMessageInPort;
import org.pbinitiative.zenbpm.example.common.application.port.in.DeployInPort;
import org.pbinitiative.zenbpm.example.common.application.port.in.PerformUserTaskInPort;
import org.pbinitiative.zenbpm.example.common.application.port.in.StartProcessInstanceInPort;
import dev.bpmcrafters.processengineapi.task.TaskInformation;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;

import static org.springframework.http.ResponseEntity.created;
import static org.springframework.http.ResponseEntity.noContent;
import static org.springframework.http.ResponseEntity.ok;

@RestController
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/simple-service-tasks")
public class SimpleServiceTaskController {

  private final DeployInPort deployPort;
  private final StartProcessInstanceInPort processInstancePort;
  private final PerformUserTaskInPort taskPort;
  private final CorrelateInPort correlatePort;
  private final CorrelateSecondMessageInPort correlateSecondPort;

  @PostMapping("/deploy")
  @SneakyThrows
  public ResponseEntity<String> deploy() {
    val info = deployPort.deploy().get();
    log.info("Deployed process {}", info.getDeploymentKey());
    return created(URI.create(info.getDeploymentKey())).build();
  }

  @PostMapping("/start-process")
  @SneakyThrows
  public ResponseEntity<String> startUseCase(Dto dto) {
    val processInstanceId = processInstancePort.startNew(dto.value, dto.intValue).get();
    log.info("Started process instance {}", processInstanceId);
    return created(URI.create(processInstanceId)).build();
  }

  @PostMapping("/correlate/{correlationKey}")
  @SneakyThrows
  public ResponseEntity<Void> correlateMessage(@PathVariable("correlationKey") String correlationKey, String value) {
    log.info("Correlated message using correlation key {}", correlationKey);
    correlatePort.correlateMessage(correlationKey, value).get();
    return noContent().build();
  }

  @PostMapping("/correlate-second/{correlationKey}")
  @SneakyThrows
  public ResponseEntity<Void> correlateSecondMessage(@PathVariable("correlationKey") String correlationKey, String value) {
    log.info("Correlated second message using correlation key {}", correlationKey);
    correlateSecondPort.correlateSecondMessage(correlationKey, value).get();
    return noContent().build();
  }

  @GetMapping("/tasks")
  @SneakyThrows
  public ResponseEntity<List<TaskInformation>> getTasks() {
    return ok(taskPort.getUserTasks().get());
  }

  @PostMapping("/tasks/{taskId}/complete")
  @SneakyThrows
  public ResponseEntity<Void> complete(@PathVariable("taskId") String taskId, String value) {
    taskPort.complete(taskId, value).get();
    return noContent().build();
  }

  @PostMapping("/tasks/{taskId}/error")
  @SneakyThrows
  public ResponseEntity<Void> error(@PathVariable("taskId") String taskId, String value) {
    taskPort.completeWithError(taskId, value).get();
    return noContent().build();
  }

  public record Dto(
    String value,
    Integer intValue
  ) {
  }


}
