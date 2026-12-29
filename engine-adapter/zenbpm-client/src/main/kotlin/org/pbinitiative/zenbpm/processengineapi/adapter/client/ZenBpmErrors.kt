/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

/** What a second execution of a call does. Every call of [ZenBpmRestClient] says it, see decision 7 in the repository's DECISIONS.md. */
internal enum class Repetition {
  /** Nothing the first one did not do. */
  HARMLESS,

  /** The same thing once more: a second instance, a second message, a second attempt spent. */
  HARMFUL,
}

/**
 * Turns the end of a call into the exception of its class. Status, method and path decide, and the [Repetition] of the call. The text
 * of the engine does not: it changes from release to release.
 */
internal object ZenBpmErrors {

  private val JOB = Regex("/v1/jobs/-?\\d+(/[a-z-]+)?")
  private val JOB_LOCK = Regex("/v1/jobs/-?\\d+/extend-lock")
  private val JOB_END = Regex("/v1/jobs/-?\\d+/(complete|fail)")
  private const val MESSAGES = "/v1/messages"

  /** The engine, or a proxy in front of it, answered with a [status] the call does not expect. */
  fun answered(call: EngineCall, status: Int, message: String, cause: Throwable? = null): ZenBpmException = with(call) {
    when {
      status == 404 && JOB.matches(path) -> ZenBpmException.Gone(message, method, path, status, cause)
      status == 409 && JOB_END.matches(path) -> ZenBpmException.Gone(message, method, path, status, cause)
      status == 409 && JOB_LOCK.matches(path) -> ZenBpmException.LockLost(message, method, path, status, cause)
      status == 404 && path == MESSAGES -> ZenBpmException.NotWaiting(message, method, path, status, cause)
      // A node that could not reach another one may have carried the command out all the same.
      status in 502..504 -> unanswered(call, status, message, cause)
      else -> ZenBpmException.Permanent(message, method, path, status, cause)
    }
  }

  /** The answer did not come, or broke off after its [status]. */
  fun unanswered(call: EngineCall, status: Int?, message: String, cause: Throwable?): ZenBpmException = when (call.repetition) {
    Repetition.HARMLESS -> ZenBpmException.Unavailable(message, call.method, call.path, status, cause)
    Repetition.HARMFUL -> outcomeUnknown(call, status, message, cause)
  }

  /** Nothing was sent, so not even a harmful call can have done anything. */
  fun notSent(call: EngineCall, message: String, cause: Throwable): ZenBpmException =
    ZenBpmException.Unavailable(message, call.method, call.path, null, cause)

  /** The engine did what it was asked for, and its answer is complete but not what `api.yaml` promises. It would be so again. */
  fun unreadable(call: EngineCall, status: Int, message: String, cause: Throwable): ZenBpmException = when (call.repetition) {
    Repetition.HARMLESS -> ZenBpmException.Permanent(message, call.method, call.path, status, cause)
    Repetition.HARMFUL -> outcomeUnknown(call, status, message, cause)
  }

  private fun outcomeUnknown(call: EngineCall, status: Int?, message: String, cause: Throwable?) =
    ZenBpmException.OutcomeUnknown("$message. Whether the engine did it is unknown, so it is not repeated", call.method, call.path, status, cause)
}
