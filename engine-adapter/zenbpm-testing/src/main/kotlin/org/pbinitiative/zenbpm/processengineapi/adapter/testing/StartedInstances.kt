/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.process.ProcessInformation
import java.util.concurrent.ConcurrentSkipListSet

/** The process instances one test started, the oldest first. */
internal class StartedInstances {

  private val keys = ConcurrentSkipListSet<Long>()

  val all: List<Long> get() = keys.toList()

  fun remember(instance: ProcessInformation) {
    keys += instance.instanceId.toLong()
  }
}
