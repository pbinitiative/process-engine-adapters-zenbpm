/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package com.example.greeting;

import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand;
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi;
import dev.bpmcrafters.processengineapi.deploy.NamedResource;
import dev.bpmcrafters.processengineapi.process.StartProcessApi;
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd;
import dev.bpmcrafters.processengineapi.springboot.lifecycle.ProcessApplicationInfrastructureReadyEvent;
import dev.bpmcrafters.processengineapi.springboot.lifecycle.ProcessApplicationRunningEvent;
import dev.bpmcrafters.processengineapi.springboot.lifecycle.TaskSubscriptionRegistrationEvent;
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd;
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi;
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd;
import dev.bpmcrafters.processengineapi.task.TaskInformation;
import dev.bpmcrafters.processengineapi.task.TaskType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** Deploys the process, starts it, and does its task. */
@Component
public class GreetingProcess {

  private static final Logger log = LoggerFactory.getLogger(GreetingProcess.class);

  private final DeploymentApi deploymentApi;
  private final StartProcessApi startProcessApi;
  private final ServiceTaskCompletionApi completionApi;

  public GreetingProcess(DeploymentApi deploymentApi, StartProcessApi startProcessApi, ServiceTaskCompletionApi completionApi) {
    this.deploymentApi = deploymentApi;
    this.startProcessApi = startProcessApi;
    this.completionApi = completionApi;
  }

  /** The engine is there from this event on. */
  @EventListener(ProcessApplicationInfrastructureReadyEvent.class)
  public void deploy() {
    deploymentApi.deploy(new DeployBundleCommand(List.of(NamedResource.fromClasspath("greeting.bpmn")), null)).join();
  }

  /** The task is found by its type in the model. */
  @EventListener
  public void subscribe(TaskSubscriptionRegistrationEvent event) {
    event.getTaskSubscriptionApi()
      .subscribeForTask(new SubscribeForTaskCmd(Map.of(), TaskType.EXTERNAL, "greet", null, this::greet, (TaskInformation task) -> {}))
      .join();
  }

  /** Tasks are delivered from this event on. */
  @EventListener(ProcessApplicationRunningEvent.class)
  public void greetKermit() {
    start("Kermit");
  }

  /** Returns the key of the process instance. */
  public String start(String name) {
    String instance = startProcessApi.startProcess(new StartProcessByDefinitionCmd("greeting", Map.of("name", name))).join().getInstanceId();
    log.info("Started the process instance {}", instance);
    return instance;
  }

  private void greet(TaskInformation task, Map<String, ?> variables) {
    String greeting = "Hello " + variables.get("name");
    // Without join() nobody would notice that the engine refused the completion.
    completionApi.completeTask(new CompleteTaskCmd(task.getTaskId(), Map.of("greeting", greeting))).join();
    log.info("{}, says the task {}", greeting, task.getTaskId());
  }
}
