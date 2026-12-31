/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** `bin/publish-snapshots.sh` uploads on GitHub Actions only, where nobody sees it before a merge. Here Maven and git are programs that note how they were called. */
internal class PublishSnapshotsTest {

  @TempDir
  lateinit var directory: Path

  @BeforeEach
  fun `copy the script and write the stand-ins`() {
    listOf("bin/publish-snapshots.sh", "pom.xml").forEach {
      Files.copy(RepositoryFiles.ofThisBuild().root.resolve(it), directory.resolve(it).createParentDirectories(), COPY_ATTRIBUTES)
    }
    program("mvnw", "echo \"$*\" >>\"$directory/calls\"")
    program("bin/stage-artifacts.sh", "echo \"staged: $*\" >>\"$directory/calls\"")
    program("stand-ins/git", "[ \"$*\" = \"ls-remote https://github.com/owner/name.git refs/heads/main\" ] && printf '$NEWEST\\trefs/heads/main\\n'")
  }

  @Test
  fun `the newest commit of main is published without its tests, with the javadoc jars`() {
    val (status, output) = publish(GITHUB)

    assertThat(status).describedAs(output).isEqualTo(0)
    assertThat(calls()).containsExactly("--batch-mode --no-transfer-progress -DskipExamples -Djavadoc -DskipTests -DskipITs deploy")
    assertThat(directory.resolve("summary").readText()).startsWith("Published the snapshot ")
  }

  /** Its run was slower than that of the commit behind it, whose artifacts it would replace. */
  @Test
  fun `an older commit publishes nothing, and that is no failure`() {
    val (status, output) = publish(GITHUB + ("GITHUB_SHA" to "0123"))

    assertThat(status).describedAs(output).isEqualTo(0)
    assertThat(calls()).isEmpty()
    assertThat(directory.resolve("summary").readText()).contains("Main has moved on to $NEWEST", "Nothing was published.")
  }

  @Test
  fun `where nobody knows the newest commit, nothing is published`() {
    program("stand-ins/git", "exit 128")

    assertThat(publish(GITHUB).first).isNotEqualTo(0)
    assertThat(calls()).isEmpty()
  }

  @Test
  fun `a version that is no snapshot is refused, also for a directory`() {
    directory.resolve("pom.xml").run { writeText(readText().replace(Regex("<revision>.*</revision>"), "<revision>2027.01.1</revision>")) }

    listOf(publish(GITHUB), publish(GITHUB, "$directory/staged")).forEach { (status, output) ->
      assertThat(status).isEqualTo(1)
      assertThat(output).contains("'2027.01.1', which is no snapshot")
    }
    assertThat(calls()).isEmpty()
  }

  @Test
  fun `a person can only look at what would be published`() {
    val (status, output) = publish(emptyMap())
    assertThat(status).isEqualTo(1)
    assertThat(output).contains("Only GitHub Actions publishes snapshots")
    assertThat(calls()).isEmpty()

    assertThat(publish(emptyMap(), "$directory/staged").first).isEqualTo(0)
    assertThat(calls()).containsExactly("staged: $directory/staged -DskipTests -DskipITs")
  }

  private fun publish(environment: Map<String, String>, vararg arguments: String): Pair<Int, String> {
    val process = ProcessBuilder(listOf("${directory.resolve("bin/publish-snapshots.sh")}") + arguments).redirectErrorStream(true)
    process.environment().run {
      keys.removeIf { it.startsWith("GITHUB_") }
      put("PATH", "${directory.resolve("stand-ins")}:${System.getenv("PATH")}")
      putAll(environment)
      put("GITHUB_STEP_SUMMARY", "${directory.resolve("summary")}")
    }
    val started = process.start()
    val output = started.inputStream.bufferedReader().readText()
    return started.waitFor() to output
  }

  private fun calls(): List<String> = directory.resolve("calls").let { if (it.exists()) it.readLines() else emptyList() }

  private fun program(file: String, script: String) {
    directory.resolve(file).createParentDirectories().writeText("#!/usr/bin/env bash\n$script\n")
    directory.resolve(file).toFile().setExecutable(true)
  }

  private companion object {
    const val NEWEST = "653615d8d1a8b81ca33eebc3e3a433b272bb8ffc"
    val GITHUB = mapOf("GITHUB_ACTIONS" to "true", "GITHUB_REPOSITORY" to "owner/name", "GITHUB_SHA" to NEWEST)
  }
}
