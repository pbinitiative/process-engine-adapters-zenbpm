/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleContext
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleParticipant
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import org.pbinitiative.zenbpm.processengineapi.adapter.task.SubscribingServiceTaskDelivery
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Starts the deliveries of the adapter when the process application lifecycle reaches `RUNNING`, and stops them at `STOPPING`, see decision 30 in the repository's DECISIONS.md.
 *
 * Neither has to come. A start can fail before `RUNNING`, and then `STOPPING` comes alone, or fail before the lifecycle begins, and then Spring only closes the bean.
 *
 * While it delivers something, it keeps the JVM alive: the threads of the deliveries do not, and an application without a web server would end right after its start.
 *
 * @param grace how long the stop may take for both deliveries together
 */
class ZenBpmDeliveryLifecycle internal constructor(
  lifecycle: ProcessApplicationLifecycle,
  private val serviceTasks: SubscribingServiceTaskDelivery?,
  private val userTasks: ScheduledUserTaskDelivery?,
  private val grace: Duration,
) : AutoCloseable {

  private val started = AtomicBoolean()
  private val stopped = AtomicBoolean()
  private val end = CountDownLatch(1)

  init {
    if (serviceTasks != null || userTasks != null) {
      lifecycle.register(At(ProcessApplicationPhase.RUNNING, ::start))
      lifecycle.register(At(ProcessApplicationPhase.STOPPING, ::close))
    }
  }

  private class At(private val phase: Int, private val act: () -> Unit) : ProcessApplicationLifecycleParticipant {
    override fun getPhase(): Int = phase
    override fun onPhase(context: ProcessApplicationLifecycleContext) = act()
  }

  /** Does nothing the second time, and nothing after the stop. */
  internal fun start() {
    if (stopped.get() || !started.compareAndSet(false, true)) return
    serviceTasks?.start()
    userTasks?.start()
    Thread({ awaitEnd() }, "zenbpm-keep-alive").apply { isDaemon = false }.start()
  }

  /** Ends both deliveries. The two waits share one [grace]: whatever started the application may kill it when the stop takes too long. */
  override fun close() {
    if (!stopped.compareAndSet(false, true)) return
    val begun = System.nanoTime()
    // A delivery of the application's own may throw, and that must not keep the other one from ending.
    try {
      userTasks?.beginStop()
    } finally {
      try {
        serviceTasks?.close()
        userTasks?.awaitEnd(grace - Duration.ofNanos(System.nanoTime() - begun))
      } finally {
        end.countDown()
      }
    }
  }

  private fun awaitEnd() {
    while (end.count > 0) {
      try {
        end.await()
      } catch (e: InterruptedException) {
        // Only the end of the delivery ends this thread.
      }
    }
  }
}
