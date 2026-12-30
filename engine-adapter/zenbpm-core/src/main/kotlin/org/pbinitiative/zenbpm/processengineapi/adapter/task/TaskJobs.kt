/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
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

/**
 * The job of a user task, however it stands with it. A node that lags behind may not know the job yet, so one that is missing is looked for a while.
 *
 * @throws ZenBpmException.Gone when the engine does not have it
 * @throws IllegalArgumentException for the job of anything else, which nobody is to change by mistake
 */
internal fun EngineCalls.jobOfUserTask(task: OpenUserTask): JobRef {
  val job = readUntil(SETTLED, { job(task.key) }) { it != null }
    ?: throw ZenBpmException.Gone("The engine has no task ${task.taskId}", "GET", pathOf(task), 404)
  require(job.isUserTask) { "The task '${task.taskId}' at '${job.elementId}' is no user task." }
  return job
}

/** As [jobOfUserTask], for what a task has to wait for. One that has ended is ended here as well, and refused. */
internal fun EngineCalls.jobOfWaitingUserTask(task: OpenUserTask, openUserTasks: OpenUserTasks): JobRef {
  val job = jobOfUserTask(task)
  if (!job.state.hasEnded) return job
  openUserTasks.endSeen(task, job.state)
  throw ZenBpmException.Gone("The user task ${task.taskId} has ended: its job is ${job.state.wireName}", "GET", pathOf(task), 200)
}

private fun pathOf(task: OpenUserTask) = "/v1/jobs/${task.key}"
