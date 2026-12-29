/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.awaitility.Awaitility.await
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** A listener that keeps what it gets. */
internal class ReceivedJobs : (WaitingJobRef) -> Unit {

  val all: MutableList<WaitingJobRef> = CopyOnWriteArrayList()

  override fun invoke(job: WaitingJobRef) {
    all += job
  }

  fun of(processInstanceKey: Long): List<WaitingJobRef> = all.filter { it.processInstanceKey == processInstanceKey }

  /** Waits for the [number]th delivery of the job of an instance. */
  fun awaitDelivery(processInstanceKey: Long, number: Int = 1): WaitingJobRef {
    eventually { of(processInstanceKey).size >= number }
    return of(processInstanceKey)[number - 1]
  }
}

/** Waits with a deadline far above what is expected, so that a slow machine does not fail a test. */
internal fun eventually(condition: () -> Boolean) {
  await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(20)).until { condition() }
}
