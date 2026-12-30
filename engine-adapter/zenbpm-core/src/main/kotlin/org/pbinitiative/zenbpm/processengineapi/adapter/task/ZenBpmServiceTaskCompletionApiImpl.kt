/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.ExecutionModeAware
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.TaskInformation
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Completes and fails service tasks.
 *
 * When the engine has accepted a command, the task ends for the application: its termination handler is called with the reason `complete`, and
 * then the future is completed. A command for a task that this application instance does not hold is sent all the same, and nobody is told of the
 * end: another instance may have got the task, or this one before it was started again.
 *
 * A future that failed leaves the task open, unless the engine says that it has ended. The application may try again.
 *
 * @param openDeliveries shared with the delivery of service tasks
 * @param retryTimeout the pause after a failure that names none. Without it the `retryBackoff` of the model decides.
 */
class ZenBpmServiceTaskCompletionApiImpl @JvmOverloads constructor(
  private val commands: EngineCommands,
  private val openDeliveries: OpenDeliveries,
  private val retryTimeout: Duration? = null,
) : ServiceTaskCompletionApi {

  /** The task of a command, and its delivery when this application instance holds one. */
  private class Task(val key: Long, val delivery: OpenDelivery?) {
    fun lockEnd(): Instant? = delivery?.lockEnd
  }

  /**
   * Completes a task. The payload reaches the process only where an output mapping of the task names it, see decision 13 in the repository's
   * DECISIONS.md.
   */
  override fun completeTask(cmd: CompleteTaskCmd): CompletableFuture<Empty> = execute(cmd, cmd.taskId, { }) { task, _ ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-118: Completing the service task ${task.key}." }
    val payload = cmd.get()
    try {
      call(task::lockEnd) { completeJob(task.key, payload) }
    } catch (e: ZenBpmException.Gone) {
      task.end(TaskInformation.DELETE)
      throw e
    } catch (e: ZenBpmException.Permanent) {
      throw afterwards(task, e, "The task was completed all the same: a later step failed", setOf(JobState.COMPLETED))
    }
  }

  /**
   * Ends a task with a BPMN error. An error event of the process that names the code catches it, and without one the job becomes an
   * incident. Both end the task for the application, see decision 14 in the repository's DECISIONS.md, which also says where the payload goes.
   *
   * The job of an execution listener cannot end with an error. The engine refuses it, and the task stays open.
   *
   * @throws IllegalArgumentException for a blank error code, which the engine would take for a failure without one
   */
  override fun completeTaskByError(cmd: CompleteTaskByErrorCmd): CompletableFuture<Empty> = execute(cmd, cmd.taskId, {
    require(cmd.errorCode.isNotBlank()) { "A BPMN error needs a code, and that of the task '${cmd.taskId}' has none." }
  }) { task, _ ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-120: Ending the service task ${task.key} with the BPMN error '${cmd.errorCode}'." }
    report(task, JobFailure(cmd.errorMessage ?: "Unknown error", errorCode = cmd.errorCode, variables = cmd.get()))
  }

  /**
   * Fails a task, so that it is delivered again while it has retries, and becomes an incident when it has none, see decision 15 in the
   * repository's DECISIONS.md. Either way the task ends for the application.
   *
   * [FailTaskCmd.retryCount] replaces the number of retries the job has left, and `0` is an incident at once. Without it the engine takes one off.
   *
   * For a task that this application instance does not hold, the failure cannot name a delivery. When its answer is lost, the future fails with
   * [ZenBpmException.OutcomeUnknown], because a second failure would spend a second retry. And a lock somebody else holds stands, so the job is
   * delivered again only when that lapsed.
   *
   * @throws IllegalArgumentException for a negative number of retries, or a negative pause
   */
  override fun failTask(cmd: FailTaskCmd): CompletableFuture<Empty> = execute(cmd, cmd.taskId, {
    JobFailure(listOfNotNull(cmd.reason, cmd.errorDetails).joinToString(": "), retries = cmd.retryCount, retryBackoff = cmd.retryBackoff ?: retryTimeout)
  }, failsTheTask = true) { task, failure ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-121: Failing the service task ${task.key}." }
    report(task, failure)
  }

  private fun EngineCalls.report(task: Task, failure: JobFailure) {
    val named = task.delivery?.named(failure) ?: failure
    try {
      call(task::lockEnd) { failJob(task.key, named) }
    } catch (e: ZenBpmException.Gone) {
      // A repeat was adopted just then, and the engine refused the failure of the delivery before it.
      if (task.delivery?.wasRenewedSince(named) == true) return report(task, failure)
      throw superseded(task, e)
    } catch (e: ZenBpmException.Permanent) {
      throw afterwards(task, e, "The task has ended as it was asked for: a later step failed", setOf(JobState.COMPLETED, JobState.TERMINATED, JobState.FAILED))
    }
  }

  private fun <P> execute(
    cmd: ExecutionModeAware, taskId: String, prepare: () -> P, failsTheTask: Boolean = false, work: EngineCalls.(Task, P) -> Unit,
  ): CompletableFuture<Empty> = commands.execute(
    cmd,
    prepare = {
      val key = requireNotNull(taskId.toLongOrNull()) { "The task id '$taskId' is none of ZenBPM, whose task ids are numbers." }
      val prepared = prepare()
      Task(key, openDeliveries[key]?.also { it.commandBegins(failsTheTask) }) to prepared
    },
    notBegun = { (task, _) -> task.delivery?.commandEnded() },
  ) { (task, prepared) ->
    try {
      work(task, prepared)
      task.end(TaskInformation.COMPLETE)
      Empty
    } finally {
      task.delivery?.commandEnded()
    }
  }

  /** The termination handler is called on this thread, so before the future is completed. */
  private fun Task.end(reason: String) {
    delivery?.end(reason)?.let(openDeliveries::conclude)
  }

  /**
   * An answer `500` does not say whether the command was carried out: the engine gives it as well when that was done and a later step failed. The
   * job itself tells whether it has ended, and then so does the task.
   *
   * @param carriedOut the states of a job this command has ended
   */
  private fun EngineCalls.afterwards(task: Task, e: ZenBpmException, explanation: String, carriedOut: Set<JobState>): ZenBpmException {
    if (e.status != 500) return e
    return when (endedState(task.key)) {
      null -> e
      in carriedOut -> e.explained(explanation).also { task.end(TaskInformation.COMPLETE) }
      else -> e.explained("The task has ended").also { task.end(TaskInformation.DELETE) }
    }
  }

  /** A `409` to a failure says that the job has ended, or that a later delivery has it. In the second case the task is not over yet. */
  private fun EngineCalls.superseded(task: Task, e: ZenBpmException.Gone): ZenBpmException {
    when (if (e.status == 404) JobState.TERMINATED else endedState(task.key)) {
      null -> return e.explained("The job is still active, so another delivery of it is the current one")
      JobState.COMPLETED -> task.end(TaskInformation.COMPLETE)
      else -> task.end(TaskInformation.DELETE)
    }
    return e
  }

  /** The state of a job that has ended, or `null` when it has not or nobody can tell. */
  private fun EngineCalls.endedState(jobKey: Long): JobState? {
    val giveUpAt = Instant.now() + SETTLED
    val job = try {
      readUntil(SETTLED, { job(jobKey) }, { giveUpAt }) { it?.state?.hasEnded == true }
    } catch (e: ZenBpmException) {
      logger.debug { "PROCESS-ENGINE-ZENBPM-119: Whether the job $jobKey has ended could not be read: ${e.message}" }
      null
    }
    return job?.state?.takeIf { it.hasEnded }
  }

  private companion object {
    /** How long the end of a job is looked for: a node that lags behind may answer. */
    val SETTLED: Duration = Duration.ofSeconds(2)
  }
}

/** `false` also for a state this version of the adapter does not know. */
internal val JobState.hasEnded: Boolean get() = this == JobState.COMPLETED || this == JobState.TERMINATED || this == JobState.FAILED
