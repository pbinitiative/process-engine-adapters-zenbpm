/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.javazenbpm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.pbinitiative.zenbpm.example.javazenbpm.ExampleUnderTest.eventually;

/** An application with a web server whose engine is not there. */
@ExtendWith(OutputCaptureExtension.class)
class WaitForTheEngineTest {

  private static final String ADAPTER = "--dev.bpm-crafters.process-api.adapter.zenbpm.";

  @Test
  void answersRequestsWhileItWaits(CapturedOutput output) throws Exception {
    CompletableFuture<WebServerInitializedEvent> server = new CompletableFuture<>();
    CompletableFuture<ConfigurableApplicationContext> context = new CompletableFuture<>();
    CompletableFuture<ConfigurableApplicationContext> started = CompletableFuture.supplyAsync(() ->
      new SpringApplicationBuilder(JavaZenBpmExampleApplication.class)
        .initializers(context::complete)
        .listeners((ApplicationListener<WebServerInitializedEvent>) server::complete)
        .run("--server.port=0", ADAPTER + "engine.rest-address=http://localhost:1", ADAPTER + "engine.startup-wait=1h"), task -> new Thread(task).start());
    try {
      eventually(() -> started.isDone() || output.getAll().contains("PROCESS-ENGINE-ZENBPM-012"));

      URI page = URI.create("http://localhost:" + server.get(1, TimeUnit.MINUTES).getWebServer().getPort() + "/v3/api-docs");
      try (HttpClient http = HttpClient.newHttpClient()) {
        assertThat(http.send(HttpRequest.newBuilder(page).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
      }
      assertThat(started).isNotDone();
    } finally {
      context.get(1, TimeUnit.MINUTES).close();
    }
    assertThat(started).failsWithin(Duration.ofMinutes(1));
  }
}
