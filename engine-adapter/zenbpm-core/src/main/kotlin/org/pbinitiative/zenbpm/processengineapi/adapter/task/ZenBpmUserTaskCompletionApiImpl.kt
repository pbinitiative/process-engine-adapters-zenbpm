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
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Completes user tasks, and ends them with a BPMN error, see decision 19 in the repository's DECISIONS.md.
 *
 * When the engine has accepted a command, the task ends for the application: its termination handler is called with the reason `complete`, and then the future is completed. There is
 * one exception, see decision 17 in the repository's DECISIONS.md: while the handler of the task runs, which may itself wait for this future, the termination handler is called after it, by
 * the delivery.
 *
 * A future that failed leaves the task open, unless the engine says that it has ended. The application may try again.
 *
 * It needs no delivery: with any strategy a task can be completed by its id.
 *
 * @param openUserTasks shared with the delivery and the modification of user tasks
 */
class ZenBpmUserTaskCompletionApiImpl(private val commands: EngineCommands, private val openUserTasks: OpenUserTasks) : UserTaskCompletionApi {

  /**
   * Completes a task. The payload reaches the process only where an output mapping of the task names it, see decision 13 in the repository's DECISIONS.md.
   *
   * The future fails with [IllegalArgumentException] when the id is that of another kind of task.
   */
  override fun completeTask(cmd: CompleteTaskCmd): CompletableFuture<Empty> = execute(cmd, cmd.taskId, { }) { task ->
    val payload = cmd.get()
    requireUserTask(task)
    logger.debug { "PROCESS-ENGINE-ZENBPM-146: Completing the user task ${task.key}." }
    send(task) { completeJob(task.key, payload) }
    openUserTasks.end(task, TaskInformation.COMPLETE, final = true)
  }

  /**
   * Ends a task with a BPMN error. An error event of the process that names the code catches it, and without one the job becomes an incident. Both end the task for the
   * application, see decision 14 in the repository's DECISIONS.md, which also says where the payload goes. When such an incident is resolved, the task is delivered again.
   *
   * A user task has no delivery to name, so the engine could not tell a repeated error from a second one. When the answer is lost, the future fails with
   * [ZenBpmException.OutcomeUnknown]: the task stays open here, and the next look of the delivery finds out.
   *
   * The future fails with [IllegalArgumentException] when the id is that of another kind of task.
   *
   * @throws IllegalArgumentException for a blank error code, which the engine would take for a failure without one
   */
  override fun completeTaskByError(cmd: CompleteTaskByErrorCmd): CompletableFuture<Empty> = execute(cmd, cmd.taskId, {
    require(cmd.errorCode.isNotBlank()) { "A BPMN error needs a code, and that of the task '${cmd.taskId}' has none." }
  }) { task ->
    val failure = JobFailure(cmd.errorMessage ?: "Unknown error", errorCode = cmd.errorCode, variables = cmd.get())
    requireUserTask(task)
    logger.debug { "PROCESS-ENGINE-ZENBPM-147: Ending the user task ${task.key} with the BPMN error '${cmd.errorCode}'." }
    send(task) { failJob(task.key, failure) }
    // Nothing says whether an event caught it. If none did, the job can become active again.
    openUserTasks.end(task, TaskInformation.COMPLETE, final = false)
  }

  private fun execute(cmd: ExecutionModeAware, taskId: String, check: () -> Unit, work: EngineCalls.(OpenUserTask) -> Unit): CompletableFuture<Empty> =
    commands.execute(cmd, prepare = { jobKeyOf(taskId).also { check() } }) { key ->
      openUserTasks.during(key) { work(it) }
      Empty
    }

  /**
   * No other kind of task is ended by mistake. A user task that has ended is left to the engine, which takes a completion that is repeated: the answer to the first may have been
   * lost.
   */
  private fun EngineCalls.requireUserTask(task: OpenUserTask) {
    if (task.wasDelivered) return
    val job = readUntil(SETTLED, { job(task.key) }) { it != null }
      ?: throw ZenBpmException.Gone("The engine has no task ${task.taskId}", "GET", "/v1/jobs/${task.key}", 404)
    require(job.isUserTask) { "The task '${task.taskId}' at '${job.elementId}' is no user task, so it cannot be ended as one." }
  }

  /** Sends what ends the task. When the engine does not take it, the task may have ended all the same, or before. */
  private fun EngineCalls.send(task: OpenUserTask, call: ZenBpmRestClient.() -> Unit) {
    try {
      call(call = call)
    } catch (e: ZenBpmException.Gone) {
      end(task, if (e.status == 404) null else settled(task.key))
      throw e
    } catch (e: ZenBpmException.Permanent) {
      // The engine answers so as well when it did what was asked for and a later step failed.
      val state = if (e.status == 500) settled(task.key)?.takeIf { it.hasEnded } else null
      if (state == null) throw e
      end(task, state)
      throw e.explained(if (state == JobState.COMPLETED) "The task is completed" else "The task has ended, and nothing says that this command did it")
    }
  }

  /** The task waits no more. The [state] of its job tells how it ended, or nothing does. */
  private fun end(task: OpenUserTask, state: JobState?) = openUserTasks.end(
    task, if (state == JobState.COMPLETED) TaskInformation.COMPLETE else TaskInformation.DELETE, final = state == JobState.COMPLETED || state == JobState.TERMINATED,
  )
}
