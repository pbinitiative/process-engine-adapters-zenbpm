/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.example.common.application.port.in;

import java.util.concurrent.Future;

public interface CorrelateSecondMessageInPort {
  /**
   * Correlates the second message, which the process waits for before it ends abnormally.
   * @param correlationKey correlation key.
   * @param value string value.
   * @return nothing.
   */
  Future<Void> correlateSecondMessage(String correlationKey, String value);
}
