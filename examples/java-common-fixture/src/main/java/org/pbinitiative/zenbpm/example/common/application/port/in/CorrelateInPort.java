/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.port.in;

import java.util.concurrent.Future;

public interface CorrelateInPort {

  /**
   * Correlates message.
   * @param correlationKey correlation key.
   * @param value string value.
   * @return nothing.
   */
  Future<Void> correlateMessage(String correlationKey, String value);
}
