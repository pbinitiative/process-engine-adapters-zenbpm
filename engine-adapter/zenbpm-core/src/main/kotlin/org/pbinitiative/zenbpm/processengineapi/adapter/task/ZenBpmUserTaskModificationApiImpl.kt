/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AssignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.UnassignTaskCmd
import dev.bpmcrafters.processengineapi.task.ModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.UserTaskModificationApi
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Changes the assignee of a user task, see decision 20 in the repository's DECISIONS.md.
 *
 * The next look of the delivery tells the handler of the task, with the reason `assign`. A command that changes nothing is not told.
 *
 * A task that has ended is refused with [org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException.Gone]. The engine itself would assign its job all the same. So a task that ends
 * between that check and the change is assigned after its end, and the future succeeds.
 *
 * It needs no delivery: with any strategy a task can be changed by its id.
 *
 * @param openUserTasks shared with the delivery and the completion of user tasks
 */
class ZenBpmUserTaskModificationApiImpl(private val commands: EngineCommands, private val openUserTasks: OpenUserTasks) : UserTaskModificationApi {

  private class NewAssignee(val name: String?)

  /**
   * Carries out [cmd].
   *
   * The future fails with [IllegalArgumentException] when the id is that of another kind of task.
   *
   * @throws UnsupportedOperationException for what ZenBPM cannot change
   * @throws IllegalArgumentException for an assignee without a name
   */
  override fun update(cmd: ModifyTaskCmd): CompletableFuture<Empty> =
    commands.execute(cmd, prepare = { jobKeyOf(cmd.taskId) to changeOf(cmd) }) { (key, assignee) ->
      openUserTasks.during(key) { task ->
        jobOfWaitingUserTask(task, openUserTasks)
        logger.debug { "PROCESS-ENGINE-ZENBPM-148: Changing the assignee of the user task $key." }
        call { assignJob(key, assignee.name) }
      }
      Empty
    }

  private fun changeOf(cmd: ModifyTaskCmd): NewAssignee = when (cmd) {
    is AssignTaskCmd -> {
      // The engine takes the empty name for nobody.
      require(cmd.assignee.isNotBlank()) { "The assignee of the task '${cmd.taskId}' has no name. ${UnassignTaskCmd::class.simpleName} takes its assignee away." }
      NewAssignee(cmd.assignee)
    }

    is UnassignTaskCmd -> NewAssignee(null)
    else -> throw UnsupportedOperationException("The command ${cmd::class.simpleName} is not supported for a user task.")
  }
}
