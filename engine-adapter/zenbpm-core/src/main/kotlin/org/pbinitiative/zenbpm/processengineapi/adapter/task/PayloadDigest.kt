/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * A payload as thirty-two bytes, to tell whether another one is the same without keeping it, which may be large. The order of the names in an object does not count.
 *
 * It is exact for what JSON is read as: objects, lists, texts, numbers and truth values. Of a class that a converter of the application makes, it knows the hash code only.
 */
internal fun digestOf(payload: Map<String, Any?>): List<Byte> {
  val digest = MessageDigest.getInstance("SHA-256")
  DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest)).use { it.value(payload) }
  return digest.digest().asList()
}

// Each value begins with its kind and its size, so that no two values are written alike.
private fun DataOutputStream.value(value: Any?) {
  when (value) {
    null -> writeByte(0)
    is Map<*, *> -> {
      writeByte(1)
      writeInt(value.size)
      value.entries.sortedBy { "${it.key}" }.forEach { (name, item) ->
        text("$name")
        value(item)
      }
    }

    is Collection<*> -> {
      writeByte(2)
      writeInt(value.size)
      value.forEach { value(it) }
    }

    is CharSequence, is Number, is Boolean -> {
      writeByte(3)
      text(value.javaClass.name)
      text("$value")
    }

    else -> {
      writeByte(4)
      text(value.javaClass.name)
      writeInt(value.hashCode())
    }
  }
}

private fun DataOutputStream.text(text: String) {
  val bytes = text.toByteArray()
  writeInt(bytes.size)
  write(bytes)
}
