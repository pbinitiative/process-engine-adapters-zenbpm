/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** For how long a node that lags behind may not know what another one has written. */
internal val SETTLED: Duration = Duration.ofSeconds(2)

/** `false` also for a state this version of the adapter does not know. */
internal val JobState.hasEnded: Boolean get() = this == JobState.COMPLETED || this == JobState.TERMINATED || this == JobState.FAILED

/** The key of the job a task id names. */
internal fun jobKeyOf(taskId: String): Long =
  requireNotNull(taskId.toLongOrNull()) { "The task id '$taskId' is none of ZenBPM, whose task ids are numbers." }

/** The state of a job as soon as it has ended or [enough] is known, else the last one, or `null` when it could not be read. */
internal fun EngineCalls.settled(jobKey: Long, enough: () -> Boolean = { false }): JobState? {
  val giveUpAt = Instant.now() + SETTLED
  return try {
    readUntil(SETTLED, { job(jobKey) }, { giveUpAt }) { it?.state?.hasEnded == true || enough() }?.state
  } catch (e: ZenBpmException) {
    logger.debug { "PROCESS-ENGINE-ZENBPM-119: Whether the job $jobKey has ended could not be read: ${e.message}" }
    null
  }
}
