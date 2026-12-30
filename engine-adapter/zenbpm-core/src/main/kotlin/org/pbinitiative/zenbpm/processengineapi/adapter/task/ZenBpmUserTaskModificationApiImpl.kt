/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AssignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.UnassignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeDatesModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.ClearPayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.DeletePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.UpdatePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.CompositeModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.ModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.UserTaskModificationApi
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * Changes the assignee and the payload of a user task, see decision 20 in the repository's DECISIONS.md.
 *
 * The next look of the delivery tells the handler of the task, with the reason `assign` or `update`. An assignment that changes nothing is not told.
 *
 * **The payload of a user task is not its own.** The engine has no variables of a task, so what is set and deleted are the variables of its process instance, or of the sub-process it is in. Every
 * other task there sees the change, and it stays when the task is completed. An output mapping of the task still reads the old value: complete the task with what was changed.
 *
 * A task that has ended is refused with [ZenBpmException.Gone]. The engine itself would assign its job all the same. So a task that ends between that check and the change is assigned after its
 * end, and the future succeeds.
 *
 * It needs no delivery: with any strategy a task can be changed by its id.
 *
 * @param openUserTasks shared with the delivery and the completion of user tasks
 */
class ZenBpmUserTaskModificationApiImpl(private val commands: EngineCommands, private val openUserTasks: OpenUserTasks) : UserTaskModificationApi {

  /** One call to the engine. */
  private sealed interface Change {
    class Assignee(val name: String?) : Change
    class Set(val variables: Map<String, Any?>) : Change
    class Delete(val name: String) : Change

    /** The variables it changes. */
    val touched: Collection<String>
      get() = when (this) {
        is Assignee -> emptyList()
        is Set -> variables.keys
        is Delete -> listOf(name)
      }

    /** What was done, for an exception. A value or a person does not belong there. */
    val done: String
      get() = when (this) {
        is Assignee -> if (name == null) "the assignee was taken away" else "the assignee was changed"
        is Set -> "${variables.keys.joinToString { "'$it'" }} set"
        is Delete -> "'$name' deleted"
      }
  }

  private data class Variable(val rowKey: Long, val name: String)

  // Until when a node may not know a variable yet that was set here.
  private val freshlySet = ConcurrentHashMap<Variable, Instant>()

  /**
   * Carries out [cmd]. A [CompositeModifyTaskCmd] is checked as a whole before anything is sent, and is then carried out part by part: ZenBPM has no call for all of them. When one part fails, the
   * parts before it stay done, and the exception names them.
   *
   * What it supplies is asked for once, on the thread of the command, and before anything is sent. The future fails with [IllegalArgumentException] when a value of it cannot be written as JSON.
   *
   * The future fails with [IllegalArgumentException] when the id is that of another kind of task, and with [UnsupportedOperationException] when a variable belongs to one iteration of a
   * multi-instance element.
   *
   * @throws UnsupportedOperationException for what ZenBPM cannot change
   * @throws IllegalArgumentException for an assignee without a name
   */
  override fun update(cmd: ModifyTaskCmd): CompletableFuture<Empty> =
    commands.execute(cmd, prepare = { jobKeyOf(cmd.taskId) to changesOf(cmd) }) { (key, asked) ->
      val changes = asked.flatMap { it() }
      // A single change is checked when it is written.
      if (changes.size > 1) changes.filterIsInstance<Change.Set>().forEach { change -> once { requireWritable(change.variables) } }
      if (changes.isNotEmpty()) {
        openUserTasks.during(key) { task ->
          val job = jobOfWaitingUserTask(task, openUserTasks)
          requireShared(job, changes.flatMap { it.touched }.distinct())
          carryOut(changes, task, job)
        }
      }
      Empty
    }

  /** What the [cmd] asks for, one supplier for each of its parts. */
  private fun changesOf(cmd: ModifyTaskCmd): List<() -> List<Change>> = when (cmd) {
    is CompositeModifyTaskCmd -> cmd.commands.flatMap { changesOf(it) }
    is AssignTaskCmd -> {
      // The engine takes the empty name for nobody.
      require(cmd.assignee.isNotBlank()) { "The assignee of the task '${cmd.taskId}' has no name. ${UnassignTaskCmd::class.simpleName} takes its assignee away." }
      listOf { listOf(Change.Assignee(cmd.assignee)) }
    }

    is UnassignTaskCmd -> listOf { listOf(Change.Assignee(null)) }
    is UpdatePayloadTaskCmd -> listOf { listOfNotNull(cmd.get().toMap().takeIf { it.isNotEmpty() }?.let { Change.Set(it) }) }
    is DeletePayloadTaskCmd -> listOf { cmd.get().distinct().map { Change.Delete(it) } }
    is ClearPayloadTaskCmd -> refuse(cmd, "ZenBPM has no variables of a task: what a user task shows are those of its process instance, which other tasks need. Delete variables by their names instead.")
    is ChangeAssignmentModifyTaskCmd -> refuse(cmd, "ZenBPM knows the assignee of a user task, and neither candidate users nor candidate groups.")
    is ChangeDatesModifyTaskCmd -> refuse(cmd, "ZenBPM knows no due date and no follow-up date of a user task.")
    else -> refuse(cmd, "ZenBPM can change the assignee and the variables of a user task, and nothing else.")
  }

  private fun refuse(cmd: ModifyTaskCmd, reason: String): Nothing =
    throw UnsupportedOperationException("${cmd::class.simpleName} is not supported for the task '${cmd.taskId}'. $reason")

  /**
   * The job of a multi-instance element holds the item of its iteration and its mapped inputs. Nothing changes them there, and the task would go on showing the old value, and be completed
   * with it, while every other iteration saw the new one.
   */
  private fun EngineCalls.requireShared(job: JobRef, names: Collection<String>) {
    val held = names.filter { it in job.inputVariables }
    if (held.isEmpty()) return
    val named = held.joinToString { "'$it'" }
    val row = readUntil(SETTLED, { instance(job.processInstanceKey) }) { it != null } ?: throw ZenBpmException.Permanent(
      "The engine has an active user task ${job.key} and does not know its process instance, so nobody can tell whether $named belongs to a single iteration. Nothing was changed", "GET",
      "/v1/process-instances/${job.processInstanceKey}", 404,
    )
    if (row.processType != ProcessType.MULTI_INSTANCE) return
    throw UnsupportedOperationException(
      "The user task ${job.key} is one iteration of a multi-instance element, and ZenBPM cannot change what belongs to a single iteration: $named."
    )
  }

  private fun EngineCalls.carryOut(changes: List<Change>, task: OpenUserTask, job: JobRef) {
    changes.forEachIndexed { index, change ->
      try {
        carryOut(change, task, job)
      } catch (e: ZenBpmException) {
        throw if (index == 0) e else e.explained("Done before that and not undone: ${changes.take(index).joinToString { it.done }}")
      }
    }
  }

  private fun EngineCalls.carryOut(change: Change, task: OpenUserTask, job: JobRef) {
    when (change) {
      is Change.Assignee -> {
        logger.debug { "PROCESS-ENGINE-ZENBPM-148: Changing the assignee of the user task ${job.key}." }
        call { assignJob(job.key, change.name) }
      }

      is Change.Set -> {
        logger.debug { "PROCESS-ENGINE-ZENBPM-149: Setting ${change.touched} for the user task ${job.key}." }
        changing(task) { set(job.processInstanceKey, change.variables) }
      }

      is Change.Delete -> {
        logger.debug { "PROCESS-ENGINE-ZENBPM-150: Deleting '${change.name}' for the user task ${job.key}." }
        changing(task, removed = setOf(change.name)) { delete(Variable(job.processInstanceKey, change.name)) }
      }
    }
  }

  /** The engine looks for the instance first, and the node it asks may not have seen it yet. */
  private fun EngineCalls.set(rowKey: Long, variables: Map<String, Any?>) {
    val missing: ZenBpmRestClient.() -> ZenBpmException? = {
      try {
        null.also { setVariables(rowKey, variables) }
      } catch (e: ZenBpmException) {
        if (e.status == 404) e else throw e
      }
    }
    readUntil(SETTLED, missing) { it == null }?.let { throw it }
    val now = openUserTasks.now()
    freshlySet.values.removeIf { it < now }
    variables.keys.forEach { freshlySet[Variable(rowKey, it)] = now + SETTLED }
  }

  /**
   * That there is no such variable is what was asked for, unless it was set here a moment ago: the node that said so may not have seen it yet. When all say so for a while, somebody else may
   * have deleted it, but nothing proves that.
   */
  private fun EngineCalls.delete(variable: Variable) {
    val isFresh = freshlySet[variable]?.let { openUserTasks.now() < it } == true
    val deleted = readUntil(SETTLED, { deleteVariable(variable.rowKey, variable.name) }) { it || !isFresh }
    if (!deleted && isFresh) throw ZenBpmException.Permanent(
      "The engine knows no variable '${variable.name}', which was set here a moment ago, so it is not certain that it is deleted. Delete it again", "DELETE",
      "/v1/process-instances/${variable.rowKey}/variables", 404,
    )
    freshlySet -= variable
  }

  /** Has the next look tell the application what [send] changes, also when nobody knows whether the engine did it. */
  private fun changing(task: OpenUserTask, removed: Set<String> = emptySet(), send: () -> Unit) {
    try {
      send()
    } catch (e: ZenBpmException) {
      if (e is ZenBpmException.Unavailable) openUserTasks.payloadChanged(task, removed, certain = false)
      throw e
    }
    openUserTasks.payloadChanged(task, removed, certain = true)
  }
}
