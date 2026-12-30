/*
 * Copyright 2026 Phactum Softwareentwicklung GmbH
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, adapted there from vanillabp/camunda8-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Clock
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Repeats a call while the engine could not be asked, which is every [ZenBpmException.Unavailable] and nothing else, see decision 7 in
 * the repository's DECISIONS.md. The one exception is [untilSomethingWaits], which an application has to ask for. A call that must not be repeated never ends in one, so any call may be handed over.
 *
 * It blocks the calling thread. An interrupt ends the pause, and the failure of the last attempt is thrown with the thread still
 * interrupted. A pause doubles and never gets longer than a second, so that the call follows soon after the engine is back.
 *
 * @property retryTime how long after the first attempt another one may begin
 */
class ZenBpmCommandRetry internal constructor(private val retryTime: Duration, private val clock: Clock, private val pause: (Duration) -> Unit) {

  constructor(retryTime: Duration = Duration.ofSeconds(30)) : this(retryTime, Clock.systemUTC(), { Thread.sleep(it.toMillis()) })

  /**
   * Makes a call and repeats it.
   *
   * @param lockEnd for a call about a job: when its lock lapses. The call is not repeated after that, for the engine may have given the
   *   job to somebody else. It is asked before and after each pause, since the lock may be extended or lost meanwhile, and not before the
   *   first attempt. Count it from the receipt of the job with the duration of the subscription: the time the engine names is on the
   *   engine's clock.
   */
  fun <T> call(lockEnd: () -> Instant? = { null }, call: () -> T): T {
    val end = clock.instant() + retryTime
    val pauses = pauses().iterator()
    var attempt = 1
    while (true) {
      try {
        return call()
      } catch (e: ZenBpmException.Unavailable) {
        val next = pauses.next()
        fun mayBegin(time: Instant) = time < listOfNotNull(end, lockEnd()).min()
        val repeat = mayBegin(clock.instant() + next) && run {
          logger.debug { "PROCESS-ENGINE-ZENBPM-001: Attempt $attempt failed and is repeated in $next: ${e.message}" }
          // A pause can last longer than it was asked to.
          paused(next) && mayBegin(clock.instant())
        }
        if (!repeat) {
          logger.debug { "PROCESS-ENGINE-ZENBPM-002: ${e.method} ${e.path} is given up after $attempt attempts." }
          throw e
        }
        attempt++
      }
    }
  }

  /**
   * Reads until the answer is [found], for a read behind a write: a node that has not seen the write yet may answer it. Returns the last
   * answer when [time] is over, whether it was found or not. A read that fails because the engine could not be asked is made again as
   * well, and thrown at the end.
   */
  fun <T> readUntil(time: Duration, read: () -> T, found: (T) -> Boolean): T {
    val end = clock.instant() + time
    for (next in pauses()) {
      val answer = try {
        Result.success(read())
      } catch (e: ZenBpmException.Unavailable) {
        Result.failure(e)
      }
      if (answer.isSuccess && found(answer.getOrThrow())) return answer.getOrThrow()
      // The last pause is cut short, so that the last read is made when the time is over and not before.
      val left = Duration.between(clock.instant(), end)
      if (left <= Duration.ZERO || !paused(minOf(next, left))) return answer.getOrThrow()
    }
    error("The pauses never end.")
  }

  /**
   * Publishes a message, and publishes it again while the engine answers that nothing waits for it, for a sender that may be faster than the
   * process. The last attempt is made when the [window] closes, and without a window there is one. Every other failure ends the window at
   * once. After several attempts the failure says so.
   *
   * **Each attempt is a message of its own,** and [ZenBpmException.NotWaiting] does not prove that the one before had no effect, see decision 25
   * in the repository's DECISIONS.md.
   *
   * @param givenUp whether the sender is still interested. It is asked before each message but the first, and ends the window: unlike a call whose
   *   answer is missing, the next message was not sent yet.
   * @param publish may be repeated by [call] inside. An attempt that waits for the engine that way can end after the window, and is the last one then.
   */
  fun <T> untilSomethingWaits(window: Duration, givenUp: () -> Boolean = { false }, publish: () -> T): T {
    val end = clock.instant() + window
    val pauses = pauses().iterator()
    var attempt = 1
    while (true) {
      try {
        return publish()
      } catch (e: ZenBpmException) {
        val pause = minOf(pauses.next(), Duration.between(clock.instant(), end))
        val repeat = e is ZenBpmException.NotWaiting && pause > Duration.ZERO && run {
          // Not the text of the engine, which quotes the correlation key.
          logger.debug { "PROCESS-ENGINE-ZENBPM-011: Nothing waits for the message at attempt $attempt. It is published again in $pause." }
          paused(pause) && !givenUp()
        }
        if (!repeat) {
          throw if (attempt == 1) e else e.explained("This was attempt $attempt. The engine answered 404 to each one before, and any of them may have had an effect.")
        }
        attempt++
      }
    }
  }

  private fun paused(duration: Duration): Boolean = try {
    pause(duration)
    true
  } catch (e: InterruptedException) {
    Thread.currentThread().interrupt()
    false
  }

  private fun pauses(): Sequence<Duration> = generateSequence(FIRST_PAUSE) { minOf(it.multipliedBy(2), LONGEST_PAUSE) }

  private companion object {
    val FIRST_PAUSE: Duration = Duration.ofMillis(50)
    val LONGEST_PAUSE: Duration = Duration.ofSeconds(1)
  }
}
