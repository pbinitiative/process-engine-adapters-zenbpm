/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.ExecutionModeAware
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Runs the commands of every API of the adapter: on which thread, and what becomes of a failure. The APIs reach the engine only through
 * the [EngineCalls] they get here, so none of them calls it without the repetition of [ZenBpmCommandRetry].
 *
 * @param executor runs the commands that are not synchronous, see decision 39 in the repository's DECISIONS.md. It must not make one
 *   command wait for another: what the application adds to a future may run on its threads, and may wait for a command of its own. One
 *   virtual thread per command does. Whoever creates it ends it.
 */
class EngineCommands(private val client: ZenBpmRestClient, private val retry: ZenBpmCommandRetry, private val executor: Executor) {

  /** The same calls, for the parts of the adapter that act without a command, such as the delivery of tasks. */
  val calls = EngineCalls(client, retry)

  /**
   * Runs a command in its execution mode, see decision 41 in the repository's DECISIONS.md.
   *
   * What [prepare] throws is thrown by this call, and what [work] throws fails the future, as the same exception in every mode. So
   * [prepare] checks the command, and reads what the caller may take away once it has its future back.
   *
   * A command that is cancelled before it begins does nothing. Once it has begun, cancelling its future does not end it, but no further
   * message is published for it, see [EngineCalls.callUntilSomethingWaits].
   *
   * @param prepare runs on the caller's thread and calls no engine
   * @param notBegun is told of what was prepared when [work] will never run, because the command was cancelled in time or the executor refused it
   * @param work runs on the executor, or on the caller's thread for [ExecutionMode.SYNC]
   * @throws UnsupportedOperationException for [ExecutionMode.PREFLIGHT_CHECK], before anything else happens
   */
  fun <P, T> execute(command: ExecutionModeAware, prepare: () -> P, notBegun: (P) -> Unit = {}, work: EngineCalls.(P) -> T): CompletableFuture<T> {
    val mode = command.executionMode()
    if (mode == ExecutionMode.PREFLIGHT_CHECK) {
      throw UnsupportedOperationException("ZenBPM cannot check a command without executing it, so ${ExecutionMode.PREFLIGHT_CHECK} is not supported.")
    }
    val prepared = prepare()
    val future = CompletableFuture<T>()
    val run = Runnable {
      // Cancelled while it waited for its thread. Later it is too late: what was sent cannot be taken back.
      if (future.isDone) return@Runnable notBegun(prepared)
      // Everything, an Error too: nobody else would hear of it, and the caller would wait forever.
      try {
        future.complete(EngineCalls(client, retry, future::isDone).work(prepared))
      } catch (e: Throwable) {
        future.completeExceptionally(e)
      }
    }
    when (mode) {
      ExecutionMode.SYNC -> run.run()
      else -> try {
        executor.execute(run)
      } catch (e: RejectedExecutionException) {
        notBegun(prepared)
        future.completeExceptionally(e)
      }
    }
    return future
  }
}

/**
 * The engine, as the adapter may call it. Every call blocks its thread.
 *
 * @param givenUp whether nobody waits for the command any more that these calls belong to
 */
class EngineCalls internal constructor(
  private val client: ZenBpmRestClient,
  private val retry: ZenBpmCommandRetry,
  private val givenUp: () -> Boolean = { false },
) {

  /**
   * Makes a call, and repeats it while the engine cannot be asked and a repetition does no harm.
   *
   * @param lockEnd for a call about a job this application instance holds: when its lock lapses, on the clock of this machine. The call is
   *   not repeated after that.
   */
  fun <T> call(lockEnd: () -> Instant? = { null }, call: ZenBpmRestClient.() -> T): T = retry.call(lockEnd) { client.call() }

  /**
   * Publishes a message, and again while nothing waits for it and the future of the command is not done, see [ZenBpmCommandRetry.untilSomethingWaits].
   * Each attempt is made with [call].
   */
  fun <T> callUntilSomethingWaits(window: Duration, publish: ZenBpmRestClient.() -> T): T =
    retry.untilSomethingWaits(window, givenUp) { call(call = publish) }

  /** Makes a call once, for a caller who repeats at a pace of its own. */
  fun <T> once(call: ZenBpmRestClient.() -> T): T = client.call()

  /**
   * Reads until the answer is [found] or [time] is over, and returns the last one. For what somebody may have written a moment ago: a node
   * of the engine that has not seen it yet may answer.
   *
   * @param giveUpAt when the read is not repeated any more while the engine cannot be asked. Without it that takes as long as for a command.
   */
  fun <T> readUntil(time: Duration, read: ZenBpmRestClient.() -> T, giveUpAt: () -> Instant? = { null }, found: (T) -> Boolean): T =
    retry.readUntil(time, { call(giveUpAt, read) }, found)
}
