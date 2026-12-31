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
   *
   * It is asked for by this call. What the supplier throws is thrown to the caller, and the task stays open.
   */
  override fun completeTask(cmd: CompleteTaskCmd): CompletableFuture<Empty> = execute(cmd, cmd.taskId, { cmd.get().toMap() }) { task, payload ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-118: Completing the service task ${task.key}." }
    try {
      call(task::lockEnd) { completeJob(task.key, payload) }
      task.endSuccessor()
    } catch (e: ZenBpmException.Gone) {
      task.end(TaskInformation.DELETE)
      throw e
    } catch (e: ZenBpmException.Permanent) {
      throw completedAfterwards(task, e)
    }
  }

  /**
   * Ends a task with a BPMN error. An error event of the process that names the code catches it, and without one the job becomes an
   * incident. Both end the task for the application, see decision 14 in the repository's DECISIONS.md, which also says where the payload goes.
   *
   * The job of an execution listener cannot end with an error. The engine refuses it, and the task stays open.
   *
   * The payload is asked for as in [completeTask].
   *
   * @throws IllegalArgumentException for a blank error code, which the engine would take for a failure without one
   */
  override fun completeTaskByError(cmd: CompleteTaskByErrorCmd): CompletableFuture<Empty> = execute(cmd, cmd.taskId, {
    require(cmd.errorCode.isNotBlank()) { "A BPMN error needs a code, and that of the task '${cmd.taskId}' has none." }
    JobFailure(cmd.errorMessage ?: "Unknown error", errorCode = cmd.errorCode, variables = cmd.get().toMap())
  }) { task, failure ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-120: Ending the service task ${task.key} with the BPMN error '${cmd.errorCode}'." }
    report(task, failure)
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
  }) { task, failure ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-121: Failing the service task ${task.key}." }
    report(task, failure)
  }

  private fun EngineCalls.report(task: Task, failure: JobFailure) {
    val named = task.delivery?.named(failure) ?: failure
    try {
      call(task::lockEnd) { failJob(task.key, named) }
    } catch (e: ZenBpmException.Gone) {
      val refusal = refused(task, named, e)
      // A repeat was adopted just then, and the engine refused the failure of the delivery before it.
      if (task.delivery?.wasRenewedSince(named) == true) return report(task, failure)
      throw refusal
    } catch (e: ZenBpmException.Permanent) {
      throw failedAfterwards(task, named, e)
    }
  }

  /**
   * What [prepare] throws is thrown to the caller: the payload supplier of the application may do its work in there, and tell by an exception how the task is to end, see
   * decision 51 in the repository's DECISIONS.md. So it runs before the command begins for the task. Nobody would end a command that never was.
   *
   * The delivery is the one that is open when the call is made, and not one that takes its place while the supplier works: a failure that comes of that work must not end the next attempt.
   */
  private fun <P> execute(
    cmd: ExecutionModeAware, taskId: String, prepare: () -> P, work: EngineCalls.(Task, P) -> Unit,
  ): CompletableFuture<Empty> = commands.execute(
    cmd,
    prepare = {
      val key = jobKeyOf(taskId)
      val delivery = openDeliveries[key]
      val prepared = prepare()
      delivery?.let(openDeliveries::commandBegins)
      Task(key, delivery) to prepared
    },
    notBegun = { (task, _) -> task.commandEnded() },
  ) { (task, prepared) ->
    try {
      work(task, prepared)
      task.end(TaskInformation.COMPLETE)
      Empty
    } finally {
      task.commandEnded()
    }
  }

  /** The termination handler is called on this thread, so before the future is completed. */
  private fun Task.end(reason: String, lockRemains: Boolean = false) {
    delivery?.endByCommand(reason, lockRemains)?.let(openDeliveries::conclude)
  }

  /**
   * The job was completed, and with it the delivery of it that is open now. That is another one than the task's when the job was delivered anew while the payload supplier worked: a completion names no
   * delivery, and the engine takes it for the current one.
   */
  private fun Task.endSuccessor(lockRemains: Boolean = false) {
    openDeliveries[key]?.takeIf { it !== delivery }?.endUnlessCommanded(TaskInformation.COMPLETE, lockRemains)?.let(openDeliveries::conclude)
  }

  private fun Task.commandEnded() {
    delivery?.let(openDeliveries::commandEnded)
  }

  /**
   * An answer `500` does not say whether the command was carried out: the engine gives it as well when that was done and a later step failed. The
   * job itself tells whether it has ended, and then so does the task. The engine keeps the lock of such a job.
   */
  private fun EngineCalls.completedAfterwards(task: Task, e: ZenBpmException): ZenBpmException {
    if (e.status != 500) return e
    return when (settled(task.key)) {
      JobState.COMPLETED -> e.explained("The task is completed all the same").also {
        task.end(TaskInformation.COMPLETE, lockRemains = true)
        task.endSuccessor(lockRemains = true)
      }
      JobState.TERMINATED, JobState.FAILED -> e.explained("The task has ended").also { task.end(TaskInformation.DELETE, lockRemains = true) }
      else -> e
    }
  }

  /**
   * As [completedAfterwards]. But a job that has ended does not say what ended it: its instance may have been cancelled at the same time. So the
   * failure is sent once more. The engine accepts it when it recorded it for this delivery before, and refuses it for a job that ended otherwise,
   * and each of the two frees the lock.
   */
  private fun EngineCalls.failedAfterwards(task: Task, named: JobFailure, e: ZenBpmException): ZenBpmException {
    if (e.status != 500) return e
    val state = settled(task.key)?.takeIf { it.hasEnded } ?: return e
    // Without a token the engine could not tell a repeat from a second failure.
    var lockRemains = named.deliveryToken == null
    val recorded = named.deliveryToken != null && try {
      once { failJob(task.key, named) }
      true
    } catch (again: ZenBpmException) {
      lockRemains = again !is ZenBpmException.Gone
      false
    }
    task.end(if (recorded || state == JobState.COMPLETED) TaskInformation.COMPLETE else TaskInformation.DELETE, lockRemains)
    return e.explained(if (recorded) "The task has ended as it was asked for: a later step failed" else "The task has ended, and nothing says that this command did it")
  }

  /** A refused failure says that the job has ended, or that a later delivery has it. In the second case the task is not over yet. */
  private fun EngineCalls.refused(task: Task, named: JobFailure, e: ZenBpmException.Gone): ZenBpmException {
    when (if (e.status == 404) JobState.TERMINATED else settled(task.key) { task.delivery?.isPast(named) == true }) {
      JobState.ACTIVE -> return e.explained("The job is still active, so another delivery of it is the current one")
      null, JobState.UNKNOWN -> return e.explained("Whether the job has ended could not be read")
      JobState.COMPLETED -> task.end(TaskInformation.COMPLETE)
      else -> task.end(TaskInformation.DELETE)
    }
    return e
  }

}
