/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import java.time.Duration
import java.util.concurrent.ThreadLocalRandom

/**
 * How the job stream paces its attempts.
 *
 * @property first pause after the first failure. Each further one doubles it, up to [longest].
 * @property headersWithin how long the engine may take to accept a call
 * @property stableAfter how long a call has to last for the pauses to begin with [first] again. A call that delivered a job counts too.
 */
internal open class Backoff(
  private val first: Duration = Duration.ofSeconds(1),
  private val longest: Duration = Duration.ofSeconds(30),
  val headersWithin: Duration = Duration.ofSeconds(20),
  val stableAfter: Duration = Duration.ofSeconds(30),
) {

  /** The pause after [failures] calls in a row, less up to a fifth, so that the clients of a restarted engine do not come all at once. */
  open fun pause(failures: Int): Duration {
    val doubled = first.multipliedBy(1L shl (failures - 1).coerceIn(0, 20))
    val pause = minOf(doubled, longest).toNanos()
    return Duration.ofNanos(pause - ThreadLocalRandom.current().nextLong(pause / 5 + 1))
  }
}
