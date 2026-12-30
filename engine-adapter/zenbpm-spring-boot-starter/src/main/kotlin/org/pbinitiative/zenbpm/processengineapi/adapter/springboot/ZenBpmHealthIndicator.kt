/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.springframework.boot.health.contributor.AbstractHealthIndicator
import org.springframework.boot.health.contributor.Health

/**
 * Up when the engine takes calls over REST, see decision 48 in the repository's DECISIONS.md. It asks once, and that may take `engine.request-timeout`.
 *
 * What the job stream does and how far the lifecycle is are details and change nothing: a stream that is down opens again by itself, and would otherwise take every instance of the
 * application out of service at once.
 *
 * @param stream `null` when the adapter delivers no service tasks
 */
class ZenBpmHealthIndicator(
  private val client: ZenBpmRestClient,
  private val stream: ZenBpmJobStream?,
  private val lifecycle: ProcessApplicationLifecycle,
) : AbstractHealthIndicator("The engine could not be asked for its health.") {

  override fun doHealthCheck(builder: Health.Builder) {
    // Before the question, so that they are there when it fails.
    stream?.let { builder.withDetail("jobStream", describe(it.state)) }
    builder.withDetail("lifecycle", lifecycle.getPhase().let { ProcessApplicationPhase.getName(it) ?: "$it" })
    val readiness = client.ready()
    if (readiness.reasons.isNotEmpty()) builder.withDetail("reasons", readiness.reasons)
    if (readiness.ready) builder.up() else builder.down()
  }

  private fun describe(state: JobStreamState): String = when (state) {
    JobStreamState.NotOpened -> "not opened"
    JobStreamState.Connecting -> "connecting"
    JobStreamState.Connected -> "connected"
    is JobStreamState.Down -> "down since ${state.since}, ${state.attempts} attempts failed: ${state.reason}"
    JobStreamState.Closed -> "closed"
  }
}
