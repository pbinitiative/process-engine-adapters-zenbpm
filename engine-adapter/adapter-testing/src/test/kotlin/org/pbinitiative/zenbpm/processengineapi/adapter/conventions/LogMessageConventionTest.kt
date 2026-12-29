/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class LogMessageConventionTest {

  @TempDir
  lateinit var directory: Path

  @Test
  fun `every log message of this repository begins with an id of its own`() {
    val repository = RepositoryFiles.ofThisBuild()

    assertThat(LogMessageConvention.violations(repository)).isEmpty()
    assertThat(LogMessageConvention.messages(repository)).isPositive()
  }

  @Test
  fun `the guide names the range of every module`() {
    val guide = RepositoryFiles.ofThisBuild().root.resolve("AGENTS.md").readText()

    assertThat(LogMessageConvention.RANGES).allSatisfy { module, range ->
      assertThat(guide).contains("| `$module` | %03d to %03d |".format(range.first, range.last))
    }
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      """logger.info { "PROCESS-ENGINE-ZENBPM-001: a ${'$'}b" }""",
      """logger.warn(e) { "PROCESS-ENGINE-ZENBPM-099: a" }""",
      "logger.error(e.cause()) {\n  \"PROCESS-ENGINE-ZENBPM-001: a\"\n}",
      "val a = 1",
    ]
  )
  fun `a message with an id is accepted`(code: String) {
    source("zenbpm-client", code)

    assertThat(violations()).isEmpty()
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      """logger.info { "a" }""",
      """logger.warn(e) { "a PROCESS-ENGINE-ZENBPM-001: b" }""",
      """logger.debug("a")""",
      """logger.info { "PROCESS-ENGINE-ZENBPM-1: a" }""",
      """logger.info { "PROCESS-ENGINE-ZENBPM-001: a" }; logger.info { "b" }""",
    ]
  )
  fun `a message without an id is a violation`(code: String) {
    source("zenbpm-client", code)

    assertThat(violations()).anyMatch { it.contains("do not begin with an id") }
  }

  @Test
  fun `an id of another module's range is a violation`() {
    source("zenbpm-core", """logger.info { "PROCESS-ENGINE-ZENBPM-001: a" }""")

    assertThat(violations()).containsExactly("engine-adapter/zenbpm-core/src/main/kotlin/A.kt: the id 001 is not in the range of zenbpm-core")
  }

  @Test
  fun `an id that is used twice is a violation`() {
    source("zenbpm-client", """logger.info { "PROCESS-ENGINE-ZENBPM-001: a" }""")
    source("zenbpm-client", """logger.info { "PROCESS-ENGINE-ZENBPM-001: b" }""", "B")

    assertThat(violations()).singleElement().asString().startsWith("the id 001 is used 2 times").contains("A.kt", "B.kt")
  }

  private fun source(module: String, code: String, name: String = "A") =
    directory.resolve("engine-adapter/$module/src/main/kotlin/$name.kt").createParentDirectories().writeText(code)

  private fun violations() = LogMessageConvention.violations(RepositoryFiles(directory))
}
