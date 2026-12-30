/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException

private const val AN_INSTANCE_MAY_EXIST =
  "An instance may exist all the same: the engine answers like this also when it failed after it had created one. Look for it before you repeat this."

/**
 * Makes a [call] that creates or moves an instance, and adds a [doubt] to its failure where the engine may have acted all the same. The engine
 * answers with the [statuses] when nothing happened, and also when it stored what it did and failed afterwards, and names no instance then. Which
 * statuses these are depends on the call, see decision 23 in the repository's DECISIONS.md for a start, and see decision 25 in the
 * repository's DECISIONS.md for a message.
 */
internal fun <T> inDoubtAt(vararg statuses: Int, doubt: String = AN_INSTANCE_MAY_EXIST, call: () -> T): T = try {
  call()
} catch (e: ZenBpmException) {
  throw if (statuses.any { it == e.status }) e.explained(doubt) else e
}
