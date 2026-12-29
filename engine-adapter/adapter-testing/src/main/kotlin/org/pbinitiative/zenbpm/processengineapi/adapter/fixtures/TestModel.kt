/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.fixtures

import java.util.UUID

/**
 * A model of this module under a name of its own. The engine the tests share is never cleaned, so two tests must not deploy the
 * same process. In the files the job type, the message name and everything else the engine knows by name starts with the name of the
 * file, and [bpmn] and [dmn] replace that name in the whole text.
 */
class TestModel private constructor(
  /** The process id, the job type and the message name; for decisions, what their ids start with. */
  val id: String,
  val content: ByteArray,
) {

  /** The same model with [old] replaced, for a test that needs a second version. */
  fun with(old: String, new: String): TestModel {
    val text = content.decodeToString()
    require(old in text) { "'$old' is not in the model '$id'." }
    return TestModel(id, text.replace(old, new).encodeToByteArray())
  }

  companion object {

    fun bpmn(name: String): TestModel = read(name, "bpmn")

    fun dmn(name: String): TestModel = read(name, "dmn")

    private fun read(name: String, extension: String): TestModel {
      val file = requireNotNull(TestModel::class.java.getResource("$name.$extension")) { "There is no model '$name.$extension'." }
      val id = "$name-${UUID.randomUUID().toString().take(8)}"
      return TestModel(id, file.readText().replace(name, id).encodeToByteArray())
    }
  }
}
