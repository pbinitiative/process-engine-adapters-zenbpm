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
import kotlin.io.path.copyTo
import kotlin.io.path.createParentDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class EnginePinConventionTest {

  @TempDir
  lateinit var directory: Path

  @Test
  fun `the copies of the engine's files, the README, the compose file and the quickstart name the pin of the root POM`() {
    assertThat(EnginePinConvention.violations(RepositoryFiles.ofThisBuild())).isEmpty()
  }

  @Test
  fun `moving the pin in the root POM alone is a violation everywhere`() {
    copyOfThisRepository()
    replaceIn("pom.xml", COMMIT_OF_THE_PIN, "0123456789abcdef0123456789abcdef01234567")
    replaceIn("pom.xml", Regex("<zenbpm.image>.*</zenbpm.image>"), "<zenbpm.image>zenbpm:0123456789ab</zenbpm.image>")

    assertThat(EnginePinConvention.violations(RepositoryFiles(directory))).hasSize(8)
  }

  @ParameterizedTest
  @ValueSource(strings = ["$CLIENT/zenbpm/api.yaml", "$CLIENT/proto/zenbpm.proto", "README.md"])
  fun `a place that still names another commit is a violation`(file: String) {
    copyOfThisRepository()
    replaceIn(file, COMMIT_OF_THE_PIN, "0123456789abcdef0123456789abcdef01234567")

    assertThat(EnginePinConvention.violations(RepositoryFiles(directory))).singleElement().asString().contains(file).contains("commit")
  }

  @Test
  fun `a compose file that still starts another image is a violation`() {
    copyOfThisRepository()
    replaceIn(COMPOSE, Regex("image: zenbpm:.*"), "image: zenbpm:0123456789ab")

    assertThat(EnginePinConvention.violations(RepositoryFiles(directory))).singleElement().asString().contains(COMPOSE).contains("image")
  }

  @Test
  fun `a compose file that names the pin anywhere but at the engine is a violation`() {
    copyOfThisRepository()
    val pinned = Regex("image: (zenbpm:.*)").find(directory.resolve(COMPOSE).readText())!!.groupValues[1]
    replaceIn(COMPOSE, Regex("image: zenbpm:.*"), "image: other # $pinned")
    replaceIn(COMPOSE, Regex("image: ghcr.*"), "image: $pinned")

    assertThat(EnginePinConvention.violations(RepositoryFiles(directory))).singleElement().asString().contains(COMPOSE).contains("other")
  }

  /** The name of the container and the text around the command say nothing about what is started. */
  @Test
  fun `a quickstart whose command still starts another image is a violation`() {
    copyOfThisRepository()
    val pinned = Regex("(?m)^docker run .* (zenbpm:.*)$").find(directory.resolve(QUICKSTART).readText())!!.groupValues[1]
    replaceIn(QUICKSTART, Regex("(?m)^(docker run .*) zenbpm:.*$"), "$1 zenbpm:0123456789ab\n# $pinned")

    assertThat(EnginePinConvention.violations(RepositoryFiles(directory))).singleElement().asString().contains(QUICKSTART).contains("zenbpm:0123456789ab").doesNotContain("[$pinned")
  }

  @Test
  fun `an old commit left beside the new one is a violation`() {
    copyOfThisRepository()
    replaceIn("README.md", Regex("## Supported engine\n"), "## Supported engine\n\nBefore: 0123456789abcdef0123456789abcdef01234567\n")

    assertThat(EnginePinConvention.violations(RepositoryFiles(directory))).singleElement().asString().contains("README.md")
  }

  private fun copyOfThisRepository() {
    val root = RepositoryFiles.ofThisBuild().root
    listOf("pom.xml", "README.md", "$CLIENT/zenbpm/api.yaml", "$CLIENT/proto/zenbpm.proto", COMPOSE, QUICKSTART).forEach {
      root.resolve(it).copyTo(directory.resolve(it).createParentDirectories())
    }
  }

  private fun replaceIn(file: String, old: Regex, new: String) {
    val path = directory.resolve(file)
    path.writeText(path.readText().replace(old, new))
  }

  private companion object {
    const val CLIENT = "engine-adapter/zenbpm-client/src/main"
    const val QUICKSTART = "docs/quickstart-zenbpm.md"
    const val COMPOSE = "examples/java-zenbpm/docker-compose.yaml"
    val COMMIT_OF_THE_PIN = Regex("""\b[0-9a-f]{40}\b""")
  }
}
