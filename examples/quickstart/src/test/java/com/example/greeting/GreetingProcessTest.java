/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package com.example.greeting;

import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer;
import dev.bpmcrafters.processengineapi.testing.jgiven.ActionStage;
import dev.bpmcrafters.processengineapi.testing.jgiven.AssertStage;
import dev.bpmcrafters.processengineapi.testing.jgiven.ProcessScenarioTest;
import org.junit.jupiter.api.Test;

import java.util.Map;

@UseProcessTestInitializer(qualifier = "zenbpm")
class GreetingProcessTest extends ProcessScenarioTest<GreetingProcessTest.Actions, GreetingProcessTest.Assertions> {

  @Test
  void theProcessEndsWithAGreeting() {
    given()
      .processIsDeployed("greeting.bpmn");
    when()
      .processIsStartedByDefinition("greeting", Map.of("name", "Kermit"))
      .and()
      .externalTaskIsCompleted("greet", Map.of("greeting", "Hello Kermit"));
    then()
      .processIsFinished()
      .and()
      .processHasPassedInOrder("asked", "greet", "greeted")
      .and()
      .processPayloadContains(Map.of("greeting", "Hello Kermit"));
  }

  static class Actions extends ActionStage<Actions> {}

  static class Assertions extends AssertStage<Assertions> {}
}
