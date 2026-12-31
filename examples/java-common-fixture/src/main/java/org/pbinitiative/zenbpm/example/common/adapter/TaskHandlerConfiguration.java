/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.adapter;

import org.pbinitiative.zenbpm.example.common.adapter.in.process.ExecuteActionTaskHandler;
import org.pbinitiative.zenbpm.example.common.adapter.in.process.SendingTaskHandler;
import org.pbinitiative.zenbpm.example.common.adapter.out.process.UserTaskAdapter;
import dev.bpmcrafters.processengineapi.task.support.UserTaskSupport;
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi;
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi;
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TaskHandlerConfiguration {

  @Bean
  public ExecuteActionTaskHandler doAction1(
      TaskSubscriptionApi taskSubscriptionApi,
      ServiceTaskCompletionApi serviceTaskCompletionApi
  ) {
    return new ExecuteActionTaskHandler(taskSubscriptionApi, serviceTaskCompletionApi);
  }

  @Bean
  public SendingTaskHandler doAction2(TaskSubscriptionApi taskSubscriptionApi, ServiceTaskCompletionApi serviceTaskCompletionApi) {
    return new SendingTaskHandler(taskSubscriptionApi, serviceTaskCompletionApi);
  }

  @Bean
  public UserTaskAdapter userTaskHandler(UserTaskSupport support, UserTaskCompletionApi userTaskCompletionApi) {
    return new UserTaskAdapter(support, userTaskCompletionApi);
  }

  @Bean
  public UserTaskSupport userTaskSupport() {
    return new UserTaskSupport();
  }

  @Bean
  public UserTaskSupportLifecycleBinding userTaskSupportLifecycleBinding(
      UserTaskSupport userTaskSupport,
      TaskSubscriptionApi taskSubscriptionApi
  ) {
    return new UserTaskSupportLifecycleBinding(userTaskSupport, taskSubscriptionApi);
  }

}
