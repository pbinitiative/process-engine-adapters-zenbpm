/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.task.RefreshableDelivery
import java.time.Duration
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

/**
 * Looks for user tasks, at once and then again and again, on one thread of its own. The time between two looks counts from the end of the one before, so that a handler that
 * took long is not followed by all the looks it held up.
 */
internal class ScheduledUserTaskDelivery(private val delivery: RefreshableDelivery, private val timeBetweenLooks: Duration) {

  // It has no thread before the first look.
  private val looks = ScheduledThreadPoolExecutor(1) { Thread(it, "zenbpm-user-tasks").apply { isDaemon = true } }

  /** To be called once, and not after [beginStop]. */
  fun start() {
    looks.scheduleWithFixedDelay(::look, 0, timeBetweenLooks.toNanos(), TimeUnit.NANOSECONDS)
  }

  /** From now on there is no further look, and one that runs calls no further handler. This does not wait for it. */
  fun beginStop() {
    looks.shutdown()
    (delivery as? AutoCloseable)?.close()
  }

  /** Waits up to [time] for the look that may still run. */
  fun awaitEnd(time: Duration) {
    val ended = try {
      looks.awaitTermination(time.toNanos(), TimeUnit.NANOSECONDS)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      looks.isTerminated
    }
    if (!ended) logger.warn { "PROCESS-ENGINE-ZENBPM-403: A handler of user tasks still runs after the time the stop of the application may take. It is not waited for any longer." }
  }

  private fun look() {
    try {
      delivery.refresh()
    } catch (e: Throwable) {
      // An executor would drop every further look without a word.
      logger.error(e) { "PROCESS-ENGINE-ZENBPM-402: A look at the user tasks failed. The next one comes in $timeBetweenLooks." }
    }
  }
}
