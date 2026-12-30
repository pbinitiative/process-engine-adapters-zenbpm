/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Counts the jobs that hold a slot at the engine though no handler works on them and none will: the tasks that are open after their handler
 * returned, and those that ended here while the engine keeps their lock. The cap of their type is raised by them, see decision 42 in the
 * repository's DECISIONS.md.
 *
 * @param changed is told that the number of a job type changed, a short moment later, so that a burst of tasks is one change
 */
internal class HeldSlots(private val timer: DeliveryTimer, private val changed: (jobType: String) -> Unit) {

  private val held = ConcurrentHashMap<String, Int>()
  private val announced = ConcurrentHashMap.newKeySet<String>()

  fun of(jobType: String): Int = held[jobType] ?: 0

  fun take(jobType: String) {
    held.merge(jobType, 1, Int::plus)
    announce(jobType)
  }

  fun release(jobType: String) {
    held.computeIfPresent(jobType) { _, number -> (number - 1).takeIf { it > 0 } }
    announce(jobType)
  }

  /** Takes a slot until the engine gives up the lock that lapses at [lockEnd]. */
  fun takeUntil(jobType: String, lockEnd: Instant) {
    take(jobType)
    val left = Duration.between(Instant.now(), lockEnd).coerceAtLeast(Duration.ZERO)
    timer.later(left + LAPSE) { release(jobType) }
  }

  private fun announce(jobType: String) {
    if (announced.add(jobType)) {
      timer.later(BURST) {
        // First, so that a change during the call is announced again.
        announced.remove(jobType)
        changed(jobType)
      }
    }
  }

  private companion object {
    val BURST: Duration = Duration.ofMillis(100)

    /** What the engine may take to notice that a lock lapsed. */
    val LAPSE: Duration = Duration.ofSeconds(1)
  }
}
