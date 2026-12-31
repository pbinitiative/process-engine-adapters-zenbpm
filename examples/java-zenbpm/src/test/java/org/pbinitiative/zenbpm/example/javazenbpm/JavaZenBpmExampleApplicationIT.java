/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.javazenbpm;

import dev.bpmcrafters.processengineapi.process.StartProcessApi;
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.pbinitiative.zenbpm.example.common.adapter.shared.SimpleProcessWorkflowConst;
import org.pbinitiative.zenbpm.example.common.adapter.shared.SimpleProcessWorkflowConst.Elements;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.pbinitiative.zenbpm.example.javazenbpm.ExampleUnderTest.eventually;

/** The application with its own handlers, driven by its HTTP requests. The scenario tests take the place of the handlers. */
class JavaZenBpmExampleApplicationIT {

  private static final String PATH = "/simple-service-tasks";
  private static ExampleUnderTest example;

  private final String correlationKey = UUID.randomUUID().toString();

  @BeforeAll
  static void start() {
    example = new ExampleUnderTest();
    assertThat(example.send("POST", PATH + "/deploy").statusCode()).isEqualTo(201);
  }

  @AfterAll
  static void stop() {
    if (example != null) example.close();
  }

  @Test
  void runsTheProcessToItsEnd() {
    String instance = started(1);

    String task = userTaskOf(instance);
    assertThat(example.send("POST", PATH + "/tasks/" + task + "/complete?value=done").statusCode()).isEqualTo(204);
    example.awaitElement(instance, Elements.EVENT_RECEIVED_MESSAGE);
    assertThat(example.send("POST", PATH + "/correlate/" + correlationKey + "?value=delivered").statusCode()).isEqualTo(204);

    example.awaitState(instance, "completed");
    assertThat(example.history(instance)).contains(Elements.END_EVENT).doesNotContain(Elements.END_EVENT_ABNORMALLY);
    // What the handlers and the person returned came through the output mappings of the model.
    JsonNode variables = example.instance(instance).get("variables");
    assertThat(variables.get("action1").asString()).isEqualTo("value1");
    assertThat(variables.get("some-user-value").asString()).isEqualTo("done");
    assertThat(variables.get("action2").asString()).isEqualTo("value2");
    assertThat(variables.get("message-delivered-value").asString()).isEqualTo("delivered");
  }

  /** The handler throws in the payload supplier of its completion. */
  @Test
  void endsTheTaskWithAnErrorForTheAnswerToEverything() {
    String instance = started(42);

    endsAbnormally(instance);

    assertThat(example.history(instance)).doesNotContain(Elements.USER_TASK_PERFORM_TASK);
  }

  @Test
  void endsTheUserTaskWithAnError() {
    String instance = started(1);

    assertThat(example.send("POST", PATH + "/tasks/" + userTaskOf(instance) + "/error?value=wrong").statusCode()).isEqualTo(204);

    endsAbnormally(instance);
  }

  @Test
  void failsTheTaskWhenItsHandlerThrows() throws Exception {
    // Without the number the handler ends with a NullPointerException.
    String instance = example.bean(StartProcessApi.class)
      .startProcess(new StartProcessByDefinitionCmd(SimpleProcessWorkflowConst.KEY, () -> Map.of("stringValue", correlationKey), Map.of()))
      .get().getInstanceId();

    String incidents = "/v1/process-instances/" + instance + "/incidents";
    eventually(() -> !example.engine(incidents).get("items").isEmpty());

    JsonNode job = example.engine("/v1/jobs?processInstanceKey=" + instance).at("/partitions/0/items/0");
    assertThat(job.get("lastFailureMessage").asString()).contains("intValue");
    assertThat(job.get("retries").asInt()).isZero();
    assertThat(job.get("attempts").asInt()).isEqualTo(3);
  }

  @Test
  void showsItsRequests() {
    assertThat(example.send("GET", "/v3/api-docs").body()).contains(PATH + "/correlate-second/{correlationKey}");
    assertThat(example.send("GET", "/swagger-ui/index.html").statusCode()).isEqualTo(200);
  }

  private String started(int intValue) {
    var answer = example.send("POST", PATH + "/start-process?value=" + correlationKey + "&intValue=" + intValue);
    assertThat(answer.statusCode()).isEqualTo(201);
    return answer.headers().firstValue("Location").orElseThrow();
  }

  private String userTaskOf(String instance) {
    String[] found = new String[1];
    eventually(() -> {
      JsonNode tasks = JsonMapper.shared().readTree(example.send("GET", PATH + "/tasks").body());
      return tasks.valueStream()
        .filter(task -> instance.equals(task.at("/meta/processInstanceId").asString()))
        .map(task -> task.get("taskId").asString())
        .peek(id -> found[0] = id)
        .findFirst().isPresent();
    });
    return found[0];
  }

  private void endsAbnormally(String instance) {
    example.awaitElement(instance, Elements.EVENT_RECEIVED_SECOND_MESSAGE);
    assertThat(example.send("POST", PATH + "/correlate-second/" + correlationKey + "?value=delivered").statusCode()).isEqualTo(204);
    example.awaitState(instance, "completed");
    assertThat(example.history(instance)).contains(Elements.END_EVENT_ABNORMALLY).doesNotContain(Elements.END_EVENT);
  }
}
