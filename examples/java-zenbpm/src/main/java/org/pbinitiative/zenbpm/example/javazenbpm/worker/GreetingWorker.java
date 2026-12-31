/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.javazenbpm.worker;

import dev.bpmcrafters.processengine.worker.BpmnErrorOccurred;
import dev.bpmcrafters.processengine.worker.ProcessEngineWorker;
import dev.bpmcrafters.processengine.worker.Variable;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Handles a task without subscribing to it or completing it: the library process-engine-worker does both. The class has to be public, since the library calls the method by
 * reflection.
 */
@Component
public class GreetingWorker {

  /** What it returns completes the task, and the process gets of it what the output mappings of the task name. */
  @ProcessEngineWorker("greet")
  public Map<String, Object> greet(@Variable("name") String name) throws BpmnErrorOccurred {
    if (name.isBlank()) {
      throw new BpmnErrorOccurred("There is nobody to greet.", "nobody", Map.of());
    }
    return Map.of("greeting", "Hello " + name);
  }
}
