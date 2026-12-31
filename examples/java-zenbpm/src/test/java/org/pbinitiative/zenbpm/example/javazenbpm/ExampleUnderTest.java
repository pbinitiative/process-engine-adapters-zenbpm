/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.javazenbpm;

import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.awaitility.Awaitility.await;

/**
 * The application as a person starts it, used through its HTTP requests. It has an engine of its own: its handlers would take the tasks of the scenario tests on the shared one.
 */
final class ExampleUnderTest implements AutoCloseable {

  private static final String ADAPTER = "--dev.bpm-crafters.process-api.adapter.zenbpm.";

  private final ZenBpmEngineContainer engine = new ZenBpmEngineContainer();
  private final HttpClient http = HttpClient.newHttpClient();
  private final ConfigurableApplicationContext application;

  ExampleUnderTest() {
    this(List.of());
  }

  /**
   * @param beans classes the test adds to the application.
   * @param settings settings of the adapter, without their common prefix.
   */
  ExampleUnderTest(List<Class<?>> beans, String... settings) {
    engine.start();
    try {
      application = new SpringApplicationBuilder(JavaZenBpmExampleApplication.class).sources(beans.toArray(Class<?>[]::new)).run(Stream.concat(Stream.of(
        "--server.port=0",
        ADAPTER + "engine.rest-address=" + engine.getRestAddress(),
        ADAPTER + "engine.grpc-address=" + engine.getGrpcAddress(),
        ADAPTER + "user-tasks.schedule-delivery-fixed-rate-in-seconds=1"
      ), Stream.of(settings).map(setting -> ADAPTER + setting)).toArray(String[]::new));
    } catch (RuntimeException e) {
      engine.stop();
      throw e;
    }
  }

  <T> T bean(Class<T> type) {
    return application.getBean(type);
  }

  /** Sends a request to the application. */
  HttpResponse<String> send(String method, String path) {
    return exchange(method, "http://localhost:" + application.getEnvironment().getProperty("local.server.port") + path);
  }

  /** The process instance, as the engine shows it. */
  JsonNode instance(String key) {
    return engine("/v1/process-instances/" + key);
  }

  /** The elements the instance has been at, in their order. */
  List<String> history(String key) {
    return engine("/v1/process-instances/" + key + "/history?size=100").get("items").valueStream().map(element -> element.get("elementId").asString()).toList();
  }

  JsonNode engine(String path) {
    HttpResponse<String> answer = exchange("GET", engine.getRestAddress() + path);
    if (answer.statusCode() != 200) {
      throw new IllegalStateException("The engine answered " + answer.statusCode() + " to " + path + ": " + answer.body());
    }
    return JsonMapper.shared().readTree(answer.body());
  }

  void awaitState(String key, String state) {
    eventually(() -> state.equals(instance(key).get("state").asString()));
  }

  void awaitElement(String key, String element) {
    eventually(() -> instance(key).get("activeElementInstances").valueStream().anyMatch(active -> element.equals(active.get("elementId").asString())));
  }

  /** Waits with a deadline far above what is expected, so that a slow machine does not fail a test. */
  static void eventually(BooleanSupplier condition) {
    await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(100)).until(condition::getAsBoolean);
  }

  private HttpResponse<String> exchange(String method, String address) {
    try {
      return http.send(HttpRequest.newBuilder(URI.create(address)).method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    application.close();
    engine.stop();
  }
}
