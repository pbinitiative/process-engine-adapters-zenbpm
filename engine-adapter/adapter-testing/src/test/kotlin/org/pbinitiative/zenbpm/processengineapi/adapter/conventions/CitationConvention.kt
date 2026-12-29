/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * Source files cite decisions, and nothing else that has a number: no gap, no story, no epic, no question, no issue. A citation has one form, and
 * the decision it names is in `DECISIONS.md`. See decision 35 in the repository's DECISIONS.md.
 */
internal object CitationConvention {

  /** A decision a source file cites. */
  data class Citation(val file: String, val decision: Int)

  private val entry = Regex("""(?m)^### (\d+)\. """)
  private val citation = Regex("""\b[Ss]ee decision (\d+) in the repository's DECISIONS\.md""")

  private val otherForms = listOf(
    // a decision in another form, of this log or of another project's
    Regex("""\b[Dd]ecisions?\s+\d+"""),
    Regex("""\b(?:GAPS|[Gg]aps?|[Qq]uestions?|[Ss]tory|[Ss]tories|[Ee]pics?|[Ii]ssues?)\s+#?\d+"""),
    // the shorthands of the plan, a letter for decision, gap, epic, feature or story and its number
    Regex("""\b(?:[DG]\d{1,2}|E\d{2}|[EF]\d{1,2}\.\d{1,2}|S\d{1,2}\.\d{1,2}\.\d{1,2})\b"""),
  )

  // A citation may be wrapped. The line break goes together with what makes the next line a comment.
  private val wrapped = Regex("""\s*\n\s*(?:\*(?!/)|//|#)?\s*""")

  private val copiesOfTheEngine = mapOf("api.yaml" to "#", "zenbpm.proto" to "//")

  fun violations(repository: RepositoryFiles): List<String> {
    val decisions = entry.findAll(repository.root.resolve("DECISIONS.md").readText()).map { it.groupValues[1].toInt() }.toList()
    val doubled = decisions.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.map { "DECISIONS.md has more than one entry $it" }
    val missing = citations(repository).filter { it.decision !in decisions }.map { "${it.file}: cites decision ${it.decision}, which is not in DECISIONS.md" }
    val malformed = sources(repository).flatMap { (file, text) ->
      val rest = text.replace(citation, "")
      otherForms.flatMap { form -> form.findAll(rest) }.map { "$file: '${it.value}' is no citation of the form AGENTS.md describes" }
    }
    return doubled + missing + malformed
  }

  fun citations(repository: RepositoryFiles): List<Citation> =
    sources(repository).flatMap { (file, text) -> citation.findAll(text).map { Citation(file, it.groupValues[1].toInt()) } }

  private fun sources(repository: RepositoryFiles): Map<String, String> {
    val files = repository.withExtension("kt", "kts", "java", "xml", "sh", "py", "yml", "yaml", "proto", "properties")
    check(files.isNotEmpty()) { "There is no source file below ${repository.root}: this check looks in the wrong place." }
    return files.associate { file ->
      val marker = copiesOfTheEngine[file.name]
      val text = file.readText()
      // of a copy only the comment lines at its beginning are ours
      val ours = if (marker == null) text else text.lineSequence().takeWhile { it.startsWith(marker) }.joinToString("\n")
      repository.nameOf(file) to ours.replace(wrapped, " ")
    }
  }
}
