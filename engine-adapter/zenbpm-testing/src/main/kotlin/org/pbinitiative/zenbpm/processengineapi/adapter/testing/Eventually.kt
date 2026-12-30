/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.testing.config.ProcessTestPollingConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import java.time.Duration

/** What one attempt of an assertion found. */
internal sealed interface Finding<out T> {

  class Holds<T>(val value: T) : Finding<T>

  /** It does not hold, and may a moment later. @property why read only for the text of the failure, so it may ask the engine */
  class NotYet(val why: () -> String) : Finding<Nothing>

  /** It does not hold and never will. */
  class Never(val why: () -> String) : Finding<Nothing>
}

/**
 * Repeats an assertion until it holds or the time is over.
 *
 * @param beforeEach runs before each attempt
 */
internal class Eventually(private val polling: ProcessTestPollingConfiguration, private val beforeEach: () -> Unit) {

  /**
   * An attempt that finds the engine away counts as one that does not hold. Everything else it throws is thrown at once, since a repetition would not change it.
   *
   * @throws AssertionError with the reason of the last attempt. That one is made when the time is over and not before.
   */
  operator fun <T> invoke(attempt: () -> Finding<T>): T {
    val begun = System.nanoTime()
    while (true) {
      // Before the attempt: one that began in time may take longer.
      val left = polling.timeout - Duration.ofNanos(System.nanoTime() - begun)
      val (why, unanswered) = try {
        beforeEach()
        when (val finding = attempt()) {
          is Finding.Holds -> return finding.value
          is Finding.Never -> throw AssertionError(finding.why())
          is Finding.NotYet -> finding.why to null
        }
      } catch (e: ZenBpmException.Unavailable) {
        { "The engine could not be asked: ${e.message}" } to e
      }
      if (left <= Duration.ZERO) throw AssertionError("${why()} That was so for ${polling.timeout}.", unanswered)
      pause(minOf(polling.pollInterval, left), why)
    }
  }

  private fun pause(time: Duration, why: () -> String) {
    try {
      Thread.sleep(time)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw AssertionError("The wait was interrupted. ${why()}", e)
    }
  }
}
