/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle

/** A delivery of tasks, which has to know when the application subscribes and unsubscribes. */
fun interface TaskSubscriptionListener {

  /**
   * A subscription came or went. The repository has the change already, and what is in it counts: two changes made at the same moment may be
   * told in the other order, and on two threads. Called on the thread of the application, so it must not block.
   */
  fun subscriptionsChanged(subscription: TaskSubscriptionHandle)
}
