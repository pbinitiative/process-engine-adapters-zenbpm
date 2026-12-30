/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls

/**
 * A task as a handler would get it, for a caller who found its job without a delivery, as a test does. It delivers nothing and remembers nothing.
 *
 * @param enricher may be that of the deliveries
 * @param openUserTasks those of the modification API, for the variables the application deleted. The engine leaves a copy of them in the job, and it takes one that keeps all to
 *   know them for a task that was never delivered.
 */
class TaskSnapshots(private val calls: EngineCalls, private val enricher: JobEnricher, private val openUserTasks: OpenUserTasks) {

  /** Whether a job is that of a user task. The one of a listener at a user task is not. */
  fun isUserTask(job: JobRef): Boolean = job.isUserTask

  /**
   * What the handler of the task would learn of it, but for the reason of a delivery. The keys of its element instance are always there, which a handler of a service task gets only
   * when it asks for them. Nothing is asked twice, so this never waits.
   *
   * @return `null` when the node that was asked does not know the process instance of the job, or not yet
   */
  fun informationOf(job: JobRef): TaskInformation? {
    val instance = try {
      enricher.owningInstance(job.processInstanceKey) { key -> calls.once { instance(key) } ?: throw NoSuchElementException("The engine has no process instance $key.") }
    } catch (_: NoSuchElementException) {
      return null
    }
    return if (job.isUserTask) job.toTaskInformation(instance) else job.toServiceTaskInformation(instance)
  }

  /**
   * The payload of a task, whatever became of it. That of a user task is as it is now, see decision 20 in the repository's DECISIONS.md. Any other has what the engine gives a worker,
   * which it wrote down when it created the job.
   *
   * @throws IllegalArgumentException for an id that is none of ZenBPM
   * @throws NoSuchElementException when the engine has no such task, also not a moment later
   */
  fun payloadOf(taskId: String): Map<String, Any?> {
    val job = found("task", taskId) { job(jobKeyOf(taskId)) }
    if (!job.isUserTask) return job.inputVariables
    val row = found("process instance", job.processInstanceKey) { instance(job.processInstanceKey) }
    return job.payloadIn(row, openUserTasks[job.key]?.deletedNames.orEmpty())
  }

  private fun <T : Any> found(what: String, key: Any, read: ZenBpmRestClient.() -> T?): T =
    calls.readUntil(SETTLED, read) { it != null } ?: throw NoSuchElementException("The engine has no $what $key.")
}
