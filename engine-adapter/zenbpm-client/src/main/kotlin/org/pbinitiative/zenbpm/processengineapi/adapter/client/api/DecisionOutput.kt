/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import org.pbinitiative.zenbpm.processengineapi.adapter.client.VariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.jsonValues

/**
 * What a decision gave, or a part of it: any JSON value. It stays the text the engine sent until somebody asks for a type, so that nothing is lost on the way, and is then
 * read by the application's [variables] converter.
 *
 * @param json one well-formed JSON value
 */
class DecisionOutput(private val json: String, private val variables: VariablesConverter) {

  private val start = json.trimStart().first()

  val isNull: Boolean get() = start == 'n'

  /** The entries of a list, and `null` when this is none. */
  fun entries(): List<DecisionOutput>? = if (start == '[') values() else null

  /** The value in an object that has exactly one, and `null` for everything else. */
  fun onlyValue(): DecisionOutput? = if (start == '{') values().singleOrNull() else null

  /** The values of an object by their names, and `null` when this is none. Throws what [VariablesConverter.fromJson] throws. */
  fun asMap(): Map<String, Any?>? = if (start == '{') variables.fromJson(json) else null

  /**
   * This as a [type], and `null` for the JSON value `null`: no mapper is asked for that, since it would make a zero of it for a primitive type. Throws an
   * [IllegalArgumentException] when it cannot be read as that type.
   */
  fun <T : Any> convertTo(type: Class<T>): T? = if (isNull) null else variables.fromJson(json, type)

  /** What it is, and not a word of its content, which is the application's data. */
  override fun toString(): String = when (start) {
    '{' -> "an object"
    '[' -> "a list"
    '"' -> "a text"
    't', 'f' -> "a boolean"
    'n' -> "null"
    else -> "a number"
  }

  private fun values() = jsonValues(json).map { DecisionOutput(it, variables) }
}
