/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name
import kotlin.io.path.relativeTo

/** The files a person wrote below [root]: no build output and nothing hidden, except the workflows in `.github`. */
internal class RepositoryFiles(val root: Path) {

  private val files: List<Path> by lazy {
    root.toFile().walkTopDown()
      .onEnter { it.toPath() == root || (it.name != "target" && (!it.name.startsWith(".") || it.name == ".github")) }
      .filter { it.isFile }
      .map { it.toPath() }
      .sorted()
      .toList()
  }

  fun matching(predicate: (Path) -> Boolean): List<Path> = files.filter(predicate)

  fun withExtension(vararg extensions: String): List<Path> = matching { file -> extensions.any { file.name.endsWith(".$it") } }

  fun nameOf(file: Path): String = file.relativeTo(root).invariantSeparatorsPathString

  companion object {

    /** This repository. Surefire names its root, see the POM of this module. */
    fun ofThisBuild(): RepositoryFiles {
      val root = checkNotNull(System.getProperty("repository.root")) {
        "The system property 'repository.root' is missing. Run the test through Maven, or set it to the root of the repository."
      }
      return RepositoryFiles(Path.of(root).toRealPath()).also {
        check(Files.isRegularFile(it.root.resolve("DECISIONS.md"))) { "'$root' is not the root of the repository." }
      }
    }
  }
}
