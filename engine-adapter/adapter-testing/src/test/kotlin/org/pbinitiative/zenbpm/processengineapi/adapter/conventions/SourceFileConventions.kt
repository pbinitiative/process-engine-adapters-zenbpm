/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import kotlin.io.path.readText

/**
 * What every Kotlin and Java file has to keep: one of the licence headers of `AGENTS.md`, see decision 36 in the repository's
 * DECISIONS.md; no wildcard import; and no test that is skipped where Docker is missing, see decision 33 in the repository's
 * DECISIONS.md.
 */
internal object SourceFileConventions {

  private const val OWN = "Copyright \\(c\\) 20\\d\\d Process Builders Initiative"
  private const val FROM_VANILLABP_ADAPTER = "Ported from pbinitiative/zenbpm-vanillabp-adapter"

  private val headers = listOf(
    // written here
    header(OWN),
    // ported from the Camunda 8 adapter
    header(
      "Copyright 2024 Holisticon AG",
      OWN,
      "Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE\\.",
    ),
    // ported from the VanillaBP adapter
    header(OWN, "$FROM_VANILLABP_ADAPTER, see NOTICE\\."),
    // ported from a file the VanillaBP adapter has itself adapted
    header(
      "Copyright 2026 Phactum Softwareentwicklung GmbH",
      OWN,
      "$FROM_VANILLABP_ADAPTER, adapted there from vanillabp/camunda8-adapter, see NOTICE\\.",
    ),
  )

  private val wildcardImport = Regex("""(?m)^\s*import\s+[\w.\s]*\.\*.*$""")

  // the switch of Testcontainers that turns a missing Docker into a green build, put together so that this file does not have it
  private val skippedWithoutDocker = Regex("disabledWithout" + "Docker\\s*=\\s*true")

  fun violations(repository: RepositoryFiles): List<String> {
    val sources = repository.withExtension("kt", "kts", "java")
    check(sources.isNotEmpty()) { "There is no Kotlin or Java file below ${repository.root}: this check looks in the wrong place." }
    return sources.flatMap { file -> violations(file.readText()).map { "${repository.nameOf(file)}: $it" } }
  }

  fun violations(source: String): List<String> = buildList {
    if (headers.none { it.matchesAt(source, 0) }) {
      add("does not start with one of the licence headers of AGENTS.md")
    }
    if (skippedWithoutDocker.containsMatchIn(source)) {
      add("is skipped where Docker is missing")
    }
    wildcardImport.findAll(source).forEach { add("has the wildcard import '${it.value.trim()}'") }
  }

  private fun header(vararg lines: String): Regex =
    Regex((lines.toList() + "SPDX-License-Identifier: Apache-2\\.0").joinToString(separator = "", prefix = "/\\*\\n", postfix = " \\*/\\n") { " \\* $it\\n" })
}
