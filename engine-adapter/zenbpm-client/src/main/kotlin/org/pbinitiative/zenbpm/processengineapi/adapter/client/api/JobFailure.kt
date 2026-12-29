/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import java.time.Duration

/**
 * Why a job could not be done, and what is to happen now.
 *
 * @property message kept at the job, and part of the incident when no retry is left
 * @property errorCode makes the failure a BPMN error, for an error event to catch. Retries are neither asked for nor spent then.
 * @property variables handed to the event that catches the error. For a failure without an error code the engine keeps them only when no
 *   retry is left.
 * @property retries how many are left. Without it the engine counts one down.
 * @property retryBackoff pause before the job is delivered again. Without it the model's `retryBackoff` holds. The engine takes whole
 *   seconds, and a fraction is rounded up.
 * @property clientId the client the job was delivered to. It or the [deliveryToken] frees the lock of the job. With neither the lock
 *   stands, and the job is delivered again when that lapsed, whatever [retryBackoff] says.
 * @property deliveryToken the delivery that failed. Only with it can the call be repeated: without one each call spends an attempt.
 */
data class JobFailure(
  val message: String? = null,
  val errorCode: String? = null,
  val variables: Map<String, Any?>? = null,
  val retries: Int? = null,
  val retryBackoff: Duration? = null,
  val clientId: String? = null,
  val deliveryToken: Long? = null,
) {
  init {
    require(retries == null || retries >= 0) { "A job cannot have $retries retries left." }
    require(retryBackoff == null || !retryBackoff.isNegative) { "A job cannot be retried after $retryBackoff." }
  }
}
