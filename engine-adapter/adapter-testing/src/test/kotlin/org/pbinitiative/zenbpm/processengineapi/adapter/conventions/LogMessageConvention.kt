/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import java.nio.file.Path
import kotlin.io.path.readText

/**
 * What a log message has to keep, see decision 32 in the repository's DECISIONS.md: it begins with an id, the id lies in the range of
 * its module, and no other message has it. Only what is published is looked at, and a logger is recognised by its name, `logger`.
 */
internal object LogMessageConvention {

  /** A module takes its next id from here. A module that is not named logs nothing yet. */
  val RANGES = mapOf(
    "zenbpm-client" to 1..99,
    "zenbpm-core" to 100..399,
    "zenbpm-spring-boot-starter" to 400..499,
    "zenbpm-testing" to 500..599,
  )

  private val message = Regex("""\blogger\.(?:trace|debug|info|warn|error|atTrace|atDebug|atInfo|atWarn|atError)\b""")
  private val begin = Regex("""\blogger\.\w+(?:\s*\([^{}]*\))?\s*\{\s*"PROCESS-ENGINE-ZENBPM-(\d{3}): """)
  private val id = Regex("""PROCESS-ENGINE-ZENBPM-(\w+)""")

  private class Use(val file: String, val module: String, val number: String)

  fun violations(repository: RepositoryFiles): List<String> = buildList {
    val uses = mutableListOf<Use>()
    sources(repository).forEach { file ->
      val name = repository.nameOf(file)
      val text = file.readText()
      val messages = message.findAll(text).count()
      val begun = begin.findAll(text).map { it.groupValues[1] }.toList()
      if (begun.size != messages) add("$name: ${messages - begun.size} of $messages log messages do not begin with an id")
      id.findAll(text).forEach { uses += Use(name, name.substringBefore("/src/").substringAfterLast('/'), it.groupValues[1]) }
    }
    uses.filter { use -> use.number.toIntOrNull().let { it == null || it !in (RANGES[use.module] ?: IntRange.EMPTY) } }
      .forEach { add("${it.file}: the id ${it.number} is not in the range of ${it.module}") }
    uses.groupBy { it.number }.filterValues { it.size > 1 }
      .forEach { (number, twice) -> add("the id $number is used ${twice.size} times: ${twice.map { it.file }.distinct().joinToString()}") }
  }

  fun messages(repository: RepositoryFiles): Int = sources(repository).sumOf { message.findAll(it.readText()).count() }

  private fun sources(repository: RepositoryFiles): List<Path> =
    repository.withExtension("kt", "java").filter { "/src/main/" in "/${repository.nameOf(it)}" }
}
