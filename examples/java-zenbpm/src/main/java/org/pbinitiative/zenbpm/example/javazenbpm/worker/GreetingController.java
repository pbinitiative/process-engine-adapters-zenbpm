/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.javazenbpm.worker;

import dev.bpmcrafters.processengineapi.process.StartProcessApi;
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Map;

/** Starts the process of the {@link GreetingWorker}. The library deploys it when the application starts. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/greetings")
public class GreetingController {

  private final StartProcessApi startProcessApi;

  @PostMapping
  @SneakyThrows
  public ResponseEntity<String> greet(String name) {
    String instanceId = startProcessApi.startProcess(new StartProcessByDefinitionCmd("greeting", () -> Map.of("name", name), Map.of())).get().getInstanceId();
    return ResponseEntity.created(URI.create(instanceId)).build();
  }
}
