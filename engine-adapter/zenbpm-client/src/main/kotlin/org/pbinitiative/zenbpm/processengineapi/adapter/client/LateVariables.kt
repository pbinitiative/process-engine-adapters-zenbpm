/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

/**
 * Variables of an answer, which are read when somebody asks for them. Most callers want something else of a job or an instance, and a value the converter cannot read must not keep that from them, nor the
 * other rows of a page.
 *
 * What asks for them then gets an [IllegalArgumentException]. It quotes nothing, since the converter may be one of the application's and quote its data.
 */
internal class LateVariables(private val json: String, private val converter: VariablesConverter) : Map<String, Any?> {

  private val read: Map<String, Any?> by lazy {
    try {
      converter.fromJson(json)
    } catch (e: RuntimeException) {
      throw IllegalArgumentException("The variables cannot be read (${e.javaClass.simpleName}).")
    }
  }

  override val size: Int get() = read.size
  override val keys: Set<String> get() = read.keys
  override val values: Collection<Any?> get() = read.values
  override val entries: Set<Map.Entry<String, Any?>> get() = read.entries

  override fun isEmpty(): Boolean = read.isEmpty()
  override fun containsKey(key: String): Boolean = read.containsKey(key)
  override fun containsValue(value: Any?): Boolean = read.containsValue(value)
  override fun get(key: String): Any? = read[key]

  override fun equals(other: Any?): Boolean = other === this || read == other
  override fun hashCode(): Int = read.hashCode()

  /** Throws nothing, for a row is written into a log as well. */
  override fun toString(): String = try {
    read.toString()
  } catch (e: IllegalArgumentException) {
    "{${e.message}}"
  }
}
