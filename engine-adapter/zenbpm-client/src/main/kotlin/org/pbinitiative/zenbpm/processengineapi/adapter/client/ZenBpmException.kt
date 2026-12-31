/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

/**
 * A call to the engine failed. Which of the subclasses it is says what the caller can do about it, see decision 7 in the
 * repository's DECISIONS.md. The text is for a person: it may quote the engine, whose wording changes, so no code reads it. The engine in
 * turn quotes variables when an expression cannot be evaluated, so the text can hold the application's data.
 *
 * A request the client refuses itself is an [IllegalArgumentException], and a call after [ZenBpmRestClient.close] an
 * [IllegalStateException].
 *
 * @property method the HTTP method
 * @property path the path, without the query, since that carries the application's values
 * @property status the status the engine answered with, `null` when no answer came
 */
sealed class ZenBpmException(
  private val reason: String,
  cause: Throwable?,
  val method: String,
  val path: String,
  val status: Int?,
) : RuntimeException("$method $path: $reason", cause) {

  /**
   * The same failure with one more sentence, for a caller who knows more about it than the call did. The class stays, since that is what
   * the application goes by. This one is the cause.
   */
  fun explained(sentence: String): ZenBpmException {
    val text = "${reason.removeSuffix(".")}. $sentence"
    // The four that are an answer of the engine always have a status.
    return when (this) {
      is Gone -> Gone(text, method, path, status!!, this)
      is NotWaiting -> NotWaiting(text, method, path, status!!, this)
      is LockLost -> LockLost(text, method, path, status!!, this)
      is Permanent -> Permanent(text, method, path, status!!, this)
      is Unavailable -> Unavailable(text, method, path, status, this)
      is OutcomeUnknown -> OutcomeUnknown(text, method, path, status, this)
    }
  }

  /**
   * The job does not wait for this command any more: the engine does not know it, or it was completed, failed or terminated.
   * A `409` to a *failure* that names its delivery has a second meaning: a later delivery took the job over, and it is still active.
   * Only reading the job tells the two apart.
   */
  class Gone(message: String, method: String, path: String, status: Int, cause: Throwable? = null) :
    ZenBpmException(message, cause, method, path, status)

  /** Nothing waits for the message, or a step after the one that took it failed. */
  class NotWaiting(message: String, method: String, path: String, status: Int, cause: Throwable? = null) :
    ZenBpmException(message, cause, method, path, status)

  /** The delivery does not hold the lock of the job any more: it lapsed, or the job was delivered again, or is at another client. */
  class LockLost(message: String, method: String, path: String, status: Int, cause: Throwable? = null) :
    ZenBpmException(message, cause, method, path, status)

  /** The engine refused the call, and would refuse it again. */
  class Permanent(message: String, method: String, path: String, status: Int, cause: Throwable? = null) :
    ZenBpmException(message, cause, method, path, status)

  /** The engine could not be asked, and asking again does no harm. This is the only class a call is repeated for by itself. */
  class Unavailable(message: String, method: String, path: String, status: Int?, cause: Throwable? = null) :
    ZenBpmException(message, cause, method, path, status)

  /**
   * Nobody knows whether the engine did what it was asked for, and a second call could do it twice. That is for the application to
   * decide.
   */
  class OutcomeUnknown(message: String, method: String, path: String, status: Int?, cause: Throwable? = null) :
    ZenBpmException(message, cause, method, path, status)
}
