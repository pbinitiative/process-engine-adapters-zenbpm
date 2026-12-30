/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import java.time.Duration
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The one thread that begins what a delivery has to do later. Nothing that may wait runs on it. */
internal class DeliveryTimer {

  private val executor = ScheduledThreadPoolExecutor(1) { Thread(it, "zenbpm-delivery-timer").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }

  val stopped: Boolean get() = executor.isShutdown

  /** `null` when the timer was stopped, and then nothing happens later. */
  fun later(pause: Duration, action: () -> Unit): ScheduledFuture<*>? = try {
    executor.schedule(action, pause.toNanos(), TimeUnit.NANOSECONDS)
  } catch (e: RejectedExecutionException) {
    null
  }

  fun stop() {
    executor.shutdownNow()
  }
}
