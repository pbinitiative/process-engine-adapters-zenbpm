/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class SourceFileConventionsTest {

  @TempDir
  lateinit var directory: Path

  @Test
  fun `every source file of this repository keeps the conventions`() {
    assertThat(SourceFileConventions.violations(RepositoryFiles.ofThisBuild())).isEmpty()
  }

  @Test
  fun `AGENTS shows a header for each origin, and each is accepted`() {
    val agents = RepositoryFiles.ofThisBuild().root.resolve("AGENTS.md").readText()

    val headers = Regex("(?s)/\\*\n.*? \\*/\n").findAll(agents).map { it.value }.toList()

    assertThat(headers).hasSize(4).doesNotHaveDuplicates().allSatisfy {
      assertThat(SourceFileConventions.violations("${it}package a\n")).isEmpty()
    }
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      "package a\n",
      "\n$OWN_HEADER",
      "/*\n * Copyright (c) 2026 Process Builders Initiative\n * SPDX-License-Identifier: MIT\n */\n",
      "/*\n * Copyright (c) 2026 Somebody Else\n * SPDX-License-Identifier: Apache-2.0\n */\n",
      "/*\n * Copyright 2026 Phactum Softwareentwicklung GmbH\n * SPDX-License-Identifier: Apache-2.0\n */\n",
    ]
  )
  fun `a source without a header, or with a foreign one, is a violation`(source: String) {
    assertThat(SourceFileConventions.violations(source)).singleElement().asString().contains("licence headers")
  }

  @ParameterizedTest
  @ValueSource(strings = ["import java.util.*", "import java.util.*;", "import static org.junit.jupiter.api.Assertions.*;"])
  fun `a wildcard import is a violation`(import: String) {
    assertThat(SourceFileConventions.violations("${OWN_HEADER}package a\n\n$import\n")).singleElement().asString().contains(import)
  }

  @Test
  fun `a test that is skipped without Docker is a violation`() {
    val test = "${OWN_HEADER}package a\n\n@Testcontainers(disabledWithout${"Docker"} = true)\nclass A\n"

    assertThat(SourceFileConventions.violations(test)).singleElement().asString().contains("Docker is missing")
  }

  @Test
  fun `Kotlin and Java are checked in main and in test, build output is not`() {
    write("a/src/main/kotlin/A.kt")
    write("a/src/test/java/B.java")
    write("a/target/generated-sources/C.java")

    assertThat(SourceFileConventions.violations(RepositoryFiles(directory)))
      .satisfiesExactly({ assertThat(it).startsWith("a/src/main/kotlin/A.kt: ") }, { assertThat(it).startsWith("a/src/test/java/B.java: ") })
  }

  @Test
  fun `finding no source at all is a failure`() {
    assertThatThrownBy { SourceFileConventions.violations(RepositoryFiles(directory)) }.hasMessageContaining("no Kotlin or Java file")
  }

  private fun write(name: String) = directory.resolve(name).createParentDirectories().writeText("class A\n")

  private companion object {
    const val OWN_HEADER = "/*\n * Copyright (c) 2026 Process Builders Initiative\n * SPDX-License-Identifier: Apache-2.0\n */\n"
  }
}
