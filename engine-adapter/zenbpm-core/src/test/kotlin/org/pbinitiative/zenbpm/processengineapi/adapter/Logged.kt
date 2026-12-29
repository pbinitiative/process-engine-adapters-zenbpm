/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter

import java.io.ByteArrayOutputStream
import java.io.PrintStream

/** What was logged while [block] ran, on whatever thread. The logger of the tests writes to the standard error stream. */
internal fun logged(block: () -> Unit): String {
  val before = System.err
  val captured = ByteArrayOutputStream()
  System.setErr(PrintStream(captured, true))
  try {
    block()
  } finally {
    System.setErr(before)
  }
  return captured.toString().also(before::print)
}
