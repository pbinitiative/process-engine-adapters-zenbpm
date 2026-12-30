/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Counts what was begun and has not ended, so that somebody can wait for the end of it. */
internal class WorkUnderWay {

  private val lock = ReentrantLock()
  private val noneLeft = lock.newCondition()
  private var number = 0

  fun begins(): Unit = lock.withLock { number++ }

  fun ends(): Unit = lock.withLock {
    number--
    if (number == 0) noneLeft.signalAll()
  }

  /** Waits until nothing is under way, or [time] is over, or the thread is interrupted, and returns how much is left. */
  fun awaitNone(time: Duration): Int = lock.withLock {
    var left = time.toNanos()
    try {
      while (number > 0 && left > 0) left = noneLeft.awaitNanos(left)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    }
    number
  }
}
