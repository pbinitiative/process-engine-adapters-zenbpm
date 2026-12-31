/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package com.example.greeting;

import org.junit.jupiter.api.Test;
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient;
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The application with its own handlers, on the engine the process tests use as well. */
@SpringBootTest
// Ends the application behind this class. Otherwise its handlers would take the tasks of the process tests.
@DirtiesContext
class GreetingApplicationTest {

  @DynamicPropertySource
  static void engine(DynamicPropertyRegistry properties) {
    ZenBpmEngineContainer engine = ZenBpmEngineContainer.shared();
    properties.add("dev.bpm-crafters.process-api.adapter.zenbpm.engine.rest-address", engine::getRestAddress);
    properties.add("dev.bpm-crafters.process-api.adapter.zenbpm.engine.grpc-address", engine::getGrpcAddress);
  }

  @Autowired
  GreetingProcess process;

  @Autowired
  ZenBpmRestClient engine;

  @Test
  void theApplicationGreets() {
    long instance = Long.parseLong(process.start("Piggy"));

    await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
      assertThat(engine.instance(instance).getVariables()).isEqualTo(Map.of("name", "Piggy", "greeting", "Hello Piggy")));
  }
}
