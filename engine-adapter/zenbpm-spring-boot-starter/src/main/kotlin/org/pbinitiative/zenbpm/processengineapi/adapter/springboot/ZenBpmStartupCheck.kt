/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleContext
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleParticipant
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmEngineWait
import java.time.Duration

/**
 * Holds the start of the application until the engine is ready, see decision 48 in the repository's DECISIONS.md.
 *
 * This comes before everything that is done at `INFRASTRUCTURE_READY`, where an application may deploy its processes: participants of one phase run in the order they were registered in,
 * and those of the application come first.
 */
class ZenBpmStartupCheck internal constructor(
  lifecycle: ProcessApplicationLifecycle,
  private val wait: ZenBpmEngineWait,
  private val time: Duration,
) : ProcessApplicationLifecycleParticipant, AutoCloseable {

  init {
    lifecycle.register(this)
  }

  override fun getPhase(): Int = ProcessApplicationPhase.INFRASTRUCTURE_READY - 1

  override fun onPhase(context: ProcessApplicationLifecycleContext) = wait.awaitReady(time)

  /** An application may be closed while it starts. Spring does not wait for the start then, and the start would go on asking. */
  override fun close() = wait.cancel()
}
