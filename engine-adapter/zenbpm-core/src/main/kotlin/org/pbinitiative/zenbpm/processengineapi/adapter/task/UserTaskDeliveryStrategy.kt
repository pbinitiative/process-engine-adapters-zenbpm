/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

/** How user tasks reach the application, see decision 17 in the repository's DECISIONS.md. */
enum class UserTaskDeliveryStrategy {

  /** [PullUserTaskDelivery] looks for them at a fixed rate. */
  SCHEDULED,

  /** The application brings a delivery of its own. The adapter accepts the subscriptions and delivers nothing. */
  CUSTOM,

  /** Nobody delivers them, and a subscription for a user task is refused. Completing and changing one by its id works all the same. */
  DISABLED;

  companion object {
    /** The property an application chooses the strategy with. */
    const val PROPERTY: String = "dev.bpm-crafters.process-api.adapter.zenbpm.user-tasks.delivery-strategy"
  }
}
