/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.port.in;

import dev.bpmcrafters.processengineapi.task.TaskInformation;

import java.util.List;
import java.util.concurrent.Future;

public interface PerformUserTaskInPort {
  /**
   * Retrieves all user tasks.
   * @return list of tasks.
   */
  Future<List<TaskInformation>> getUserTasks();

  /**
   * Completes user task by id.
   * @param taskId task id.
   * @param value value to set.
   * @return future indicating completion.
   */
  Future<Void> complete(String taskId, String value);
  /**
   * Completes user task with error by id.
   * @param taskId task id.
   * @param value value to set.
   * @return future indicating completion.
   */
  Future<Void> completeWithError(String taskId, String value);
}
