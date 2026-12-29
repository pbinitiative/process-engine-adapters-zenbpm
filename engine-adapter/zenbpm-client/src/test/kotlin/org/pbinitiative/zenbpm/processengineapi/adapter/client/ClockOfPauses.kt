/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** A clock that only the pauses of a [ZenBpmCommandRetry] move, so that a slow machine does not cost a test an attempt. */
internal class ClockOfPauses(var now: Instant = Instant.parse("2026-01-01T00:00:00Z")) : Clock() {

  /** Passes a pause at once. */
  fun pass(pause: Duration) {
    now += pause
  }

  override fun instant() = now
  override fun getZone(): ZoneId = ZoneOffset.UTC
  override fun withZone(zone: ZoneId): Clock = this
}
