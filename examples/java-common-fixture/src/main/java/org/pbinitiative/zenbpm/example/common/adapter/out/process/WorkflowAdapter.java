/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.adapter.out.process;

import org.pbinitiative.zenbpm.example.common.adapter.shared.ComplexVariable;
import org.pbinitiative.zenbpm.example.common.adapter.shared.SimpleProcessWorkflowConst;
import org.pbinitiative.zenbpm.example.common.adapter.shared.SimpleProcessWorkflowConst.Expressions;
import org.pbinitiative.zenbpm.example.common.application.port.out.WorkflowOutPort;
import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd;
import dev.bpmcrafters.processengineapi.correlation.Correlation;
import dev.bpmcrafters.processengineapi.correlation.CorrelationApi;
import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand;
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi;
import dev.bpmcrafters.processengineapi.deploy.DeploymentInformation;
import dev.bpmcrafters.processengineapi.deploy.NamedResource;
import dev.bpmcrafters.processengineapi.process.StartProcessApi;
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class WorkflowAdapter implements WorkflowOutPort {

  private final StartProcessApi startProcessApi;
  private final CorrelationApi correlationApi;
  private final DeploymentApi deploymentApi;

  @Override
  @SneakyThrows
  public DeploymentInformation deploySimpleProcess() {
    return deploymentApi.deploy(
      new DeployBundleCommand(
        List.of(
          NamedResource.fromClasspath(SimpleProcessWorkflowConst.BPMN)
        ),
        null
      )
    ).get();
  }

  @Override
  @SneakyThrows
  public String startSimpleProcess(String value, Integer intValue) {
    return startProcessApi.startProcess(
        new StartProcessByDefinitionCmd(
          SimpleProcessWorkflowConst.KEY,
          () -> Map.of(
            "stringValue", value,
            "intValue", intValue,
            "listVariable", List.of("element1", "element2"),
            "listIntVariable", List.of(12, 13, 15L),
            "toBeOrNotToBe", true,
            "complex", new ComplexVariable("foo", "bar")
          ),
          Map.of()
        )
      ).get()
      .getInstanceId();
  }

  @Override
  @SneakyThrows
  public void correlateMessage(String correlationValue, String variableValue) {
    correlationApi.correlateMessage(
      new CorrelateMessageCmd(
        Expressions.MESSAGE_1,
        () -> Map.of(
          "message-delivered-value", variableValue
        ),
        () -> Correlation.withKey(correlationValue), // ZenBPM supports correlation by key
        Map.of()
      )
    ).get();
  }

  @Override
  @SneakyThrows
  public void correlateSecondMessage(String correlationValue, String variableValue) {
    correlationApi.correlateMessage(
      new CorrelateMessageCmd(
        Expressions.MESSAGE_2,
        () -> Map.of(
          "second-message-delivered-value", variableValue
        ),
        () -> Correlation.withKey(correlationValue),
        Map.of()
      )
    ).get();
  }
}
