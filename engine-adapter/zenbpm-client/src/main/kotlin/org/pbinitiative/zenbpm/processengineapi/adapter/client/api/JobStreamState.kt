/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import java.time.Instant

/** What the job stream is doing. */
sealed interface JobStreamState {

  /** Nobody opened it yet. */
  data object NotOpened : JobStreamState

  /** It is being opened for the first time. */
  data object Connecting : JobStreamState

  /** The engine took the call. Jobs of the subscribed types arrive. */
  data object Connected : JobStreamState

  /**
   * No job arrives, and the stream is opened again by itself.
   *
   * @property attempts how many attempts to open it failed since
   * @property reason how the last call ended, for a person
   */
  data class Down(val since: Instant, val attempts: Int, val reason: String) : JobStreamState

  data object Closed : JobStreamState
}
