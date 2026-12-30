/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.CorrelationApi
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import java.util.concurrent.CompletableFuture

// The operations that move a process instance. Each does what the adapter does, and its future is done when what follows can be seen, see decision 49 in the repository's DECISIONS.md.

/** Also has the instance in [started] before the caller can know it. */
internal class SettlingStartProcessApi(private val delegate: StartProcessApi, private val started: StartedInstances, private val rest: EngineAtRest) : StartProcessApi by delegate {

  /** To cancel the future gives up the wait and not the start, whose instance is then remembered as well. Otherwise one that was under way would be left on the engine. */
  override fun startProcess(cmd: StartProcessCommand): CompletableFuture<ProcessInformation> = delegate.startProcess(cmd).settled { instance ->
    started.remember(instance)
    rest.await { listOf(instance.instanceId.toLong()) }
  }
}

internal class SettlingUserTaskCompletionApi(private val delegate: UserTaskCompletionApi, private val rest: EngineAtRest) : UserTaskCompletionApi {
  override fun completeTask(cmd: CompleteTaskCmd): CompletableFuture<Empty> = delegate.completeTask(cmd).settledOrCancelled { rest.awaitAround(cmd.taskId) }
  override fun completeTaskByError(cmd: CompleteTaskByErrorCmd): CompletableFuture<Empty> = delegate.completeTaskByError(cmd).settledOrCancelled { rest.awaitAround(cmd.taskId) }
}

internal class SettlingServiceTaskCompletionApi(private val delegate: ServiceTaskCompletionApi, private val rest: EngineAtRest) : ServiceTaskCompletionApi {
  override fun completeTask(cmd: CompleteTaskCmd): CompletableFuture<Empty> = delegate.completeTask(cmd).settledOrCancelled { rest.awaitAround(cmd.taskId) }
  override fun completeTaskByError(cmd: CompleteTaskByErrorCmd): CompletableFuture<Empty> = delegate.completeTaskByError(cmd).settledOrCancelled { rest.awaitAround(cmd.taskId) }
  override fun failTask(cmd: FailTaskCmd): CompletableFuture<Empty> = delegate.failTask(cmd).settledOrCancelled { rest.awaitAround(cmd.taskId) }
}

/** The API does not tell which instance a message reached, so this waits for those the test started. */
internal class SettlingCorrelationApi(private val delegate: CorrelationApi, private val started: StartedInstances, private val rest: EngineAtRest) : CorrelationApi by delegate {
  override fun correlateMessage(cmd: CorrelateMessageCmd): CompletableFuture<Empty> = delegate.correlateMessage(cmd).settledOrCancelled { rest.await(started::all) }
}

/**
 * A future of its own: who waits for this one can be told before an action added to it has run. It is completed with the very exception of the operation.
 *
 * @param settle runs on the thread that did the work, before anybody hears of the answer
 */
private fun <T> CompletableFuture<T>.settled(settle: (T) -> Unit): CompletableFuture<T> {
  val answer = CompletableFuture<T>()
  whenComplete { result, failure ->
    if (failure != null) {
      answer.completeExceptionally(failure)
    } else {
      settle(result)
      answer.complete(result)
    }
  }
  return answer
}

/** As [settled]. To cancel the future cancels the operation too, which does nothing if it has not begun, and publishes a message no further time. */
private fun <T> CompletableFuture<T>.settledOrCancelled(settle: (T) -> Unit): CompletableFuture<T> {
  val answer = settled(settle)
  answer.whenComplete { _, _ -> if (answer.isCancelled) cancel(false) }
  return answer
}
