/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException

/**
 * Runs a [start] or a publication, and adds a warning to its failure where the engine may have acted all the same. The engine answers with the
 * [statuses] when nothing happened, and also when it stored the instance and failed afterwards, and names no instance then. Which statuses
 * these are depends on the call, see decision 23 in the repository's DECISIONS.md.
 */
internal fun <T> inDoubtAt(vararg statuses: Int, start: () -> T): T = try {
  start()
} catch (e: ZenBpmException) {
  throw if (statuses.any { it == e.status }) {
    e.explained("An instance may exist all the same: the engine answers like this also when it failed after it had created one. Look for it before you repeat this.")
  } else {
    e
  }
}
