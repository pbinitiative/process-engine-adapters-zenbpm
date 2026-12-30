/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.TaskInformation
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * The service tasks this application instance holds, by task id. The delivery and the completion of service tasks share one, see decision 40
 * in the repository's DECISIONS.md. The repository of the Process Engine API cannot tell two deliveries of a task apart.
 */
class OpenDeliveries {

  private val deliveries = ConcurrentHashMap<Long, OpenDelivery>()

  /** The calls to the engine that only count while it holds the locks of these deliveries, so the stream must not end before them. */
  internal val calls = WorkUnderWay()

  /** The delivery of a task that has not ended, or `null`. */
  internal operator fun get(jobKey: Long): OpenDelivery? = deliveries[jobKey]?.takeIf { it.isOpen }

  /** The application sends a command for a task. [commandEnded] has to follow, whatever becomes of it. `null` when the task is not held here. */
  internal fun commandBegins(jobKey: Long): OpenDelivery? = get(jobKey)?.also {
    calls.begins()
    it.commandBegins()
  }

  /** The command was answered, or never ran. When the engine handed the job out anew meanwhile, the delivery ends here at the latest. */
  internal fun commandEnded(delivery: OpenDelivery) = try {
    delivery.commandEnded()?.let(::conclude) ?: Unit
  } finally {
    // Only now: a failure that waited for the command has begun by then.
    calls.ends()
  }

  /** The delivery a job belongs to, and whether it was there already. */
  internal class Received(val delivery: OpenDelivery, val adopted: Boolean)

  /** Takes a job in. A repeat of an open delivery renews that one. In any other case [create] makes a new delivery, and the one before it ends. */
  internal fun receive(job: WaitingJobRef, lock: JobLock, create: (OpenDelivery?) -> OpenDelivery): Received {
    var before: OpenDelivery? = null
    var adopted = false
    val delivery = deliveries.compute(job.key) { _, current ->
      adopted = current?.adopt(job, lock) == true
      if (adopted) current else create(current).also { before = current }
    }
    before?.end(TaskInformation.DELETE)?.let { concludeInBackground(it) }
    return Received(checkNotNull(delivery), adopted)
  }

  /** Tells the application that a task ended, on this thread. What the termination handler throws is logged and changes nothing. */
  internal fun conclude(ending: Ending) {
    val delivery = ending.delivery
    try {
      ending.task?.let { it.subscription.termination.accept(it.information.withReason(ending.reason)) }
    } catch (e: Throwable) {
      logger.error(e) { "PROCESS-ENGINE-ZENBPM-104: The termination handler of the service task ${delivery.taskId} failed. The task has ended all the same." }
    } finally {
      // Only now, so that a next delivery of the task finds this one, and waits for it. One whose handler was never called may end before the one it waits for.
      delivery.previous.thenRun {
        deliveries.remove(delivery.key, delivery)
        delivery.over.complete(Unit)
      }
    }
  }

  /** The delivery of tasks has stopped: nobody is told how the open tasks end, and the next delivery of each is a new one. */
  internal fun forget() = deliveries.values.forEach { it.forget() }

  /** As [conclude], for a caller whose thread must not wait for the application. */
  internal fun concludeInBackground(ending: Ending) {
    if (ending.task == null) conclude(ending) else inBackground("termination") { conclude(ending) }
  }
}

/** Runs [work] on a thread of its own, which may block: a virtual one. */
internal fun inBackground(name: String, work: () -> Unit) {
  Thread.ofVirtual().name("zenbpm-$name").start(work)
}
