/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.adapter.in.process;

import lombok.Getter;
import lombok.ToString;

import java.util.Collections;
import java.util.Map;

@Getter
@ToString
public class TaskHandlerException extends RuntimeException {
  private final String errorCode;
  private final Map<String, Object> payload;

  public TaskHandlerException(String error, Map<String, Object> payload) {
    super("Error handling task resulting in error code " + error);
    this.errorCode = error;
    this.payload = payload;
  }

  public TaskHandlerException(String error) {
    this(error, Collections.emptyMap());
  }
}
