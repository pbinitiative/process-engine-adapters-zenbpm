/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentSkipListSet

/** The process instances one test started, the oldest first. */
internal class StartedInstances {

  private val keys = ConcurrentSkipListSet<Long>()

  val all: List<Long> get() = keys.toList()

  fun remember(instance: ProcessInformation) {
    keys += instance.instanceId.toLong()
  }
}

/** Starts as [delegate] does, and has the instance in [started] before the caller can know it. */
internal class RememberingStartProcessApi(private val delegate: StartProcessApi, private val started: StartedInstances) : StartProcessApi by delegate {

  /**
   * The future is one of its own: who waits for that of [delegate] can be told before an action added to it has run. It is completed with the very exception of the start.
   *
   * To cancel it gives up the wait and not the start, whose instance is then remembered as well. Otherwise one that was under way would be left on the engine.
   */
  override fun startProcess(cmd: StartProcessCommand): CompletableFuture<ProcessInformation> {
    val answer = CompletableFuture<ProcessInformation>()
    delegate.startProcess(cmd).whenComplete { instance, failure ->
      if (failure != null) {
        answer.completeExceptionally(failure)
      } else {
        started.remember(instance)
        answer.complete(instance)
      }
    }
    return answer
  }
}
