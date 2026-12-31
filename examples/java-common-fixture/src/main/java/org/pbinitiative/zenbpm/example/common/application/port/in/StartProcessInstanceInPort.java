/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.port.in;

import java.util.concurrent.Future;

public interface StartProcessInstanceInPort {
  /**
   * Starts a new process instance.
   * @param value string value.
   * @param intValue int value.
   * @return process instance id.
   */
  Future<String> startNew(String value, Integer intValue);

}
