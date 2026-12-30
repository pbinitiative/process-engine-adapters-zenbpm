/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

/**
 * A delivery that looks for tasks when it is told to. Whoever owns it brings the clock.
 *
 * One that is [AutoCloseable] is told by its `close()` that no further handler may be called, also while a look runs. The Spring Boot starter calls it when the application
 * begins to stop, and Spring calls it again at the end, as for every bean. So a second `close()` must do nothing.
 */
fun interface RefreshableDelivery {

  /** Looks for tasks once, on the calling thread. */
  fun refresh()
}
