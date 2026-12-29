/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import java.time.Instant

/**
 * One delivery of a job over the job stream. Until its lock lapses, no other client gets the job.
 *
 * @property listenerEventType `start` or `end` for the job of an execution listener, `null` for the job of an element
 * @property inputVariables what the element sees: the variables of its scope, or only the mapped ones
 * @property headers of the task definition
 * @property retries attempts left, this one included
 * @property attempt 1 for the first attempt, one more after every failure. A delivery after a lost lock has the number of the one before.
 * @property deliveryToken identifies this delivery, and is higher than the one before. A failure and an extension of the lock name it.
 *   `null` only from an engine that is being upgraded.
 * @property lockUntil when the lock lapses, on the clock of the engine
 * @property receivedAt when the job arrived, on the clock of this machine. Count the lock from here with the duration of the
 *   subscription, where the two clocks cannot be trusted to agree.
 */
data class WaitingJobRef(
  val key: Long,
  val type: String,
  val processInstanceKey: Long,
  val elementId: String,
  val elementType: String,
  val listenerEventType: String?,
  val inputVariables: Map<String, Any?>,
  val headers: Map<String, String>,
  val createdAt: Instant,
  val retries: Int,
  val attempt: Int,
  val deliveryToken: Long?,
  val lockUntil: Instant,
  val receivedAt: Instant,
)
