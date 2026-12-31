/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.adapter.in.process;

import dev.bpmcrafters.processengineapi.Empty;
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd;
import dev.bpmcrafters.processengineapi.task.FailTaskCmd;
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi;
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd;
import dev.bpmcrafters.processengineapi.task.TaskHandler;
import dev.bpmcrafters.processengineapi.task.TaskInformation;
import dev.bpmcrafters.processengineapi.task.TaskSubscription;
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AbstractSynchronousTaskHandlerTest {

  private final TaskSubscriptionApi subscriptions = mock();
  private final ServiceTaskCompletionApi completion = mock();
  private TaskHandler handler;

  @BeforeEach
  void subscribe() {
    ArgumentCaptor<SubscribeForTaskCmd> subscription = ArgumentCaptor.captor();
    when(subscriptions.subscribeForTask(subscription.capture())).thenReturn(CompletableFuture.completedFuture(mock(TaskSubscription.class)));
    new SendingTaskHandler(subscriptions, completion).register(null);
    handler = subscription.getValue().getAction();
  }

  /** The failure of a completion is in its future only, so somebody has to look at that. */
  @Test
  void failsATaskWhoseCompletionTheEngineRefuses() {
    when(completion.completeTask(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("refused")));
    ArgumentCaptor<FailTaskCmd> failure = ArgumentCaptor.captor();
    when(completion.failTask(failure.capture())).thenReturn(CompletableFuture.completedFuture(Empty.INSTANCE));

    handle();

    verify(completion).completeTask(any(CompleteTaskCmd.class));
    assertThat(failure.getValue().getReason()).contains("refused");
    assertThat(failure.getValue().getRetryCount()).isEqualTo(2);
  }

  /** What the handler throws fails the task, so a refusal is not lost. */
  @Test
  void throwsWhenTheEngineRefusesTheErrorOfATask() {
    when(completion.completeTask(any())).thenThrow(new TaskHandlerException("code"));
    when(completion.completeTaskByError(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("refused")));

    assertThatThrownBy(this::handle).hasRootCauseMessage("refused");
  }

  @Test
  void throwsWhenTheEngineRefusesTheFailureOfATask() {
    when(completion.completeTask(any())).thenThrow(new IllegalStateException("out of order"));
    when(completion.failTask(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("refused")));

    assertThatThrownBy(this::handle).hasRootCauseMessage("refused");
  }

  private void handle() {
    handler.accept(new TaskInformation("1", Map.of(TaskInformation.RETRIES, "3")), Map.of());
  }
}
