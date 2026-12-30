/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

/**
 * Writes and reads what the application puts into a process, and nothing else: the variables of a start, a completion, a failure,
 * a message or an evaluation, and those of an instance, a job or a decision. The requests and answers around them have the
 * engine's format, which the client writes itself. So an application can plug in the mapper it uses, of whichever library and
 * however configured, without changing what the engine understands, see decision 44 in the repository's DECISIONS.md.
 */
interface VariablesConverter {

  /**
   * [variables] as a JSON object. A variable that is `null` has to be in it, because the engine tells it from one that is missing.
   * Throws an [IllegalArgumentException] for a value that cannot be written.
   */
  fun toJson(variables: Map<String, Any?>): String

  /** The variables in [json], a JSON object or `null`, which stands for none. Throws an [IllegalArgumentException] for anything else. */
  fun fromJson(json: String): Map<String, Any?>

  /**
   * [json] as a [type], for the result of a decision. It is any JSON value but `null`, which nobody asks a converter for. The type may be a primitive one. The result is
   * `null` where the mapper reads the value as none, as one may do with an empty text.
   *
   * Throws an [IllegalArgumentException] for a value that cannot be read as this type. Neither its text nor its cause may quote the value, since both get into a log.
   */
  fun <T : Any> fromJson(json: String, type: Class<T>): T?
}
