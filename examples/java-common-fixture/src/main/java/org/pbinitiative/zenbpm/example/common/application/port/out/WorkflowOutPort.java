/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.port.out;

import dev.bpmcrafters.processengineapi.deploy.DeploymentInformation;

/**
 * Workflow outbound port to support all activities around process instance.
 */
public interface WorkflowOutPort {

  /**
   * Starts new process instance.
   * @param value example string value.
   * @param intValue example intValue.
   * @return instance id.
   */
  String startSimpleProcess(String value, Integer intValue);

  void correlateMessage(String correlationValue, String variableValue);

  void correlateSecondMessage(String correlationValue, String variableValue);

  DeploymentInformation deploySimpleProcess();

}
