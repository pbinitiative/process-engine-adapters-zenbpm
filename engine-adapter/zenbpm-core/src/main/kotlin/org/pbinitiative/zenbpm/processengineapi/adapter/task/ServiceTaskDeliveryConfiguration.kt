/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import org.pbinitiative.zenbpm.processengineapi.adapter.command.LONGEST_TIME
import java.time.Duration

/**
 * How service tasks are delivered. What cannot work is refused here.
 *
 * @property lockTime how long a job is locked for this application instance at a time, unless a subscription asks for another time. The lock is
 *   extended for as long as the task is open.
 * @property maxLockTime how long a task may stay open. Then it is given up, and the engine delivers it again. A subscription that asks for a longer
 *   lock gets that one.
 * @property handlerThreads how many handlers run at once, over all job types
 * @property maxActiveJobs how many jobs of one type may run or wait for a thread. A task that is open after its handler returned is not one of
 *   them. The engine allows a thousand of both together by default.
 * @property retryTimeout pause after a failure that names none. Without it the `retryBackoff` of the model decides, see decision 15 in the
 *   repository's DECISIONS.md.
 * @property unmatchedMaxBackoff the longest pause of a job that no subscription accepts, see decision 10 in the repository's DECISIONS.md
 * @property shutdownGrace how long the end of the delivery waits for the handlers that still run and the commands under way, together
 */
class ServiceTaskDeliveryConfiguration @JvmOverloads constructor(
  val lockTime: Duration = Duration.ofMinutes(5),
  val handlerThreads: Int = 32,
  val maxActiveJobs: Int = 32,
  val retryTimeout: Duration? = null,
  val unmatchedMaxBackoff: Duration = Duration.ofMinutes(1),
  val shutdownGrace: Duration = Duration.ofSeconds(20),
  val maxLockTime: Duration = Duration.ofHours(1),
) {
  init {
    require(lockTime > Duration.ZERO) { "The lock time $lockTime is not positive." }
    require(maxLockTime > Duration.ZERO) { "The longest time a task may stay open is $maxLockTime, and is not positive." }
    // No sum of a moment and one of these leaves the range of a date then.
    listOf("lock time" to lockTime, "longest time a task may stay open" to maxLockTime, "wait of the shutdown" to shutdownGrace).forEach { (name, time) ->
      require(time <= LONGEST_TIME) { "The $name is $time, and cannot be longer than ${LONGEST_TIME.toDays()} days." }
    }
    require(handlerThreads > 0) { "Service tasks need at least one handler thread, and $handlerThreads were configured." }
    require(maxActiveJobs > 0) { "$maxActiveJobs active jobs were configured, so no service task would arrive." }
    require(retryTimeout == null || !retryTimeout.isNegative) { "A task cannot be tried again after $retryTimeout." }
    require(unmatchedMaxBackoff >= Duration.ofSeconds(2)) {
      "The longest pause of an unmatched job is $unmatchedMaxBackoff, and has to be two seconds at least, so that a part of it can be left to chance."
    }
    require(!shutdownGrace.isNegative) { "The shutdown cannot wait for $shutdownGrace." }
  }
}
