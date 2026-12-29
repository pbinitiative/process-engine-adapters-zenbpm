/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.conventions.CitationConvention.Citation
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

/** The numbers of the examples are put together at run time, because this file is a source file too. */
internal class CitationConventionTest {

  @TempDir
  lateinit var directory: Path

  @BeforeEach
  fun `a log with one entry`() = write("DECISIONS.md", "### 7. An entry\n")

  @Test
  fun `every citation in this repository has the one form and names an entry of the log`() {
    assertThat(CitationConvention.violations(RepositoryFiles.ofThisBuild())).isEmpty()
  }

  @Test
  fun `the check reads the POMs, the workflows, the scripts and the code of every module`() {
    val files = CitationConvention.citations(RepositoryFiles.ofThisBuild()).map { it.file }

    assertThat(files)
      .contains("pom.xml", ".github/workflows/checks.yml", "bin/build-engine-image.sh", "engine-adapter/zenbpm-spring-boot-starter/pom.xml")
      .anyMatch { it.startsWith("engine-adapter/zenbpm-test-container/src/main/") && it.endsWith(".kt") }
  }

  @ParameterizedTest
  @ValueSource(strings = ["A.kt", "src/A.java", "pom.xml", "bin/a.sh", "bin/a.py", ".github/workflows/a.yml", "a.properties"])
  fun `a cited decision has to be in the log, in every kind of source`(file: String) {
    write(file, "see decision ${7} in the repository's DECISIONS.md, see decision ${8} in the repository's DECISIONS.md")

    assertThat(CitationConvention.citations(repository())).containsExactly(Citation(file, 7), Citation(file, 8))
    assertThat(CitationConvention.violations(repository())).containsExactly("$file: cites decision ${8}, which is not in DECISIONS.md")
  }

  @ParameterizedTest
  @ValueSource(strings = ["/*\n * see\n * decision # in the\n * repository's DECISIONS.md\n */", "  // see decision\n  // # in the repository's DECISIONS.md", "# see decision # in the\n# repository's DECISIONS.md"])
  fun `a citation may be wrapped`(comment: String) {
    write("A.kt", comment.replace(Regex("#(?= in)"), "8"))

    assertThat(CitationConvention.citations(repository())).containsExactly(Citation("A.kt", 8))
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      "see decision #", "see decision # in DECISIONS.md", "Decision # says so", "see decisions # and 8 in the repository's DECISIONS.md",
      "VanillaBP adapter decision\n * #", "see D#", "GAPS #", "gap #", "gaps # and 8", "question #", "Questions # and 8",
      "story #", "stories # and 8", "epic #", "epics # and 8", "issue ##", "G#", "E0#", "E#.2", "F1.#", "S1.3.#",
    ]
  )
  fun `a citation in another form, or of anything else, is a violation`(text: String) {
    write("A.kt", "/* ${text.replace("#", "7")} */")

    assertThat(CitationConvention.violations(repository())).singleElement().asString().startsWith("A.kt: '")
  }

  @Test
  fun `of a copied engine file only the comment lines at the beginning are read`() {
    write("api.yaml", "# see decision ${8} in the repository's DECISIONS.md\nopenapi: 3\n# the engine's own decision ${9}\n")

    assertThat(CitationConvention.violations(repository())).singleElement().asString().contains("cites decision ${8}")
  }

  @Test
  fun `a number the log gives twice is a violation`() {
    write("DECISIONS.md", "### 7. An entry\n\n### 7. Another\n")
    write("A.kt", "class A\n")

    assertThat(CitationConvention.violations(repository())).containsExactly("DECISIONS.md has more than one entry ${7}")
  }

  @Test
  fun `finding no source at all is a failure`() {
    assertThatThrownBy { CitationConvention.violations(repository()) }.hasMessageContaining("no source file")
  }

  private fun repository() = RepositoryFiles(directory)

  private fun write(name: String, text: String) = directory.resolve(name).createParentDirectories().writeText(text)
}
