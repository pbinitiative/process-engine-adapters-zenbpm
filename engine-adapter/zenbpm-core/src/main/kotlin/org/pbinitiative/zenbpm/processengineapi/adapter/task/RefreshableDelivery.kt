/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

/** A delivery that looks for tasks when it is told to. Whoever owns it brings the clock. */
fun interface RefreshableDelivery {

  /** Looks for tasks once, on the calling thread. */
  fun refresh()
}
