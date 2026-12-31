/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.javazenbpm;

import dev.bpmcrafters.processengine.worker.ProcessEngineWorker;
import dev.bpmcrafters.processengine.worker.Variable;
import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand;
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi;
import dev.bpmcrafters.processengineapi.deploy.NamedResource;
import dev.bpmcrafters.processengineapi.process.StartProcessApi;
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.pbinitiative.zenbpm.example.javazenbpm.ExampleUnderTest.eventually;

/** Workers of the library process-engine-worker, in the application, on two threads for all handlers. */
class GreetingWorkerIT {

  private static final int THREADS = 2;
  private static ExampleUnderTest example;

  @BeforeAll
  static void start() {
    example = new ExampleUnderTest(List.of(MeetingWorker.class), "service-tasks.handler-threads=" + THREADS);
  }

  @AfterAll
  static void stop() {
    if (example != null) example.close();
  }

  @Test
  void completesTheTaskWithWhatTheWorkerReturns() {
    String instance = greeted("Kermit");

    assertThat(example.instance(instance).get("variables").get("greeting").asString()).isEqualTo("Hello Kermit");
    assertThat(example.history(instance)).contains("greeted").doesNotContain("not-greeted");
  }

  @Test
  void endsTheTaskWithTheErrorOfTheWorker() {
    String instance = greeted("");

    assertThat(example.history(instance)).contains("not-greeted").doesNotContain("greeted");
  }

  /** Without the variable the library cannot call the worker, and fails the task as it does when the worker throws. */
  @Test
  void spendsTheRetriesOfATaskThatCannotBeDone() throws Exception {
    String instance = example.bean(StartProcessApi.class).startProcess(new StartProcessByDefinitionCmd("greeting", Map::of, Map.of())).get().getInstanceId();

    String incidents = "/v1/process-instances/" + instance + "/incidents";
    eventually(() -> !example.engine(incidents).get("items").isEmpty());

    JsonNode job = example.engine("/v1/jobs?processInstanceKey=" + instance).at("/partitions/0/items/0");
    assertThat(job.get("lastFailureMessage").asString()).contains("name");
    assertThat(job.get("retries").asInt()).isZero();
    assertThat(job.get("attempts").asInt()).isEqualTo(3);
  }

  /** The library waits for the completion inside the handler. Were completions sent on the threads of the handlers, none would ever be sent here. */
  @Test
  void completesTheTasksOfWorkersThatTakeEveryThread() throws Exception {
    example.bean(DeploymentApi.class).deploy(new DeployBundleCommand(List.of(meeting()), null)).get();

    List<String> instances = new ArrayList<>();
    for (int i = 0; i < 2 * THREADS; i++) {
      instances.add(example.bean(StartProcessApi.class).startProcess(new StartProcessByDefinitionCmd("meeting", () -> Map.of("name", "Kermit"), Map.of())).get().getInstanceId());
    }

    for (String instance : instances) {
      example.awaitState(instance, "completed");
      assertThat(example.instance(instance).get("variables").get("greeting").asString()).isEqualTo("Kermit was not alone");
    }
  }

  private String greeted(String name) {
    var answer = example.send("POST", "/greetings?name=" + name);
    assertThat(answer.statusCode()).isEqualTo(201);
    String instance = answer.headers().firstValue("Location").orElseThrow();
    example.awaitState(instance, "completed");
    return instance;
  }

  /** The process of the example, with a task for the worker of this test. */
  private static NamedResource meeting() throws Exception {
    try (InputStream greeting = GreetingWorkerIT.class.getResourceAsStream("/greeting.bpmn")) {
      String model = new String(greeting.readAllBytes(), StandardCharsets.UTF_8)
        .replace("<bpmn:process id=\"greeting\"", "<bpmn:process id=\"meeting\"")
        .replace("bpmnElement=\"greeting\"", "bpmnElement=\"meeting\"")
        .replace("type=\"greet\"", "type=\"meet\"");
      return new NamedResource("meeting.bpmn", new ByteArrayInputStream(model.getBytes(StandardCharsets.UTF_8)), Map.of());
    }
  }

  /** Each call returns only when every thread is in one, so that all of them wait for their completions together. */
  public static class MeetingWorker {

    private final CyclicBarrier everybody = new CyclicBarrier(THREADS);

    @ProcessEngineWorker("meet")
    public Map<String, Object> meet(@Variable("name") String name) throws Exception {
      everybody.await(30, TimeUnit.SECONDS);
      return Map.of("greeting", name + " was not alone");
    }
  }
}
