/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import kotlin.io.path.readLines
import kotlin.io.path.readText

/**
 * The build reads the engine pin from the root POM only. The headers of the two copied engine files and the README repeat it
 * for people, and the compose file of the example starts the image, and this holds them to the POM. It checks what the copies say they are; what they contain is checked by
 * `bin/check-engine-copies.sh`, see decision 4 in the repository's DECISIONS.md.
 */
internal object EnginePinConvention {

  private const val CLIENT = "engine-adapter/zenbpm-client/src/main"
  private const val COMPOSE = "examples/java-zenbpm/docker-compose.yaml"
  private const val SECTION = "## Supported engine"

  private val anyCommit = Regex("""\b[0-9a-f]{40}\b""")
  // a tag may contain a dot, but the dot behind it ends the sentence
  private val anyImage = Regex("""\bzenbpm(?::\w(?:[\w.-]*\w)?|@sha256:[0-9a-f]{64})""")

  fun violations(repository: RepositoryFiles): List<String> {
    val pom = repository.root.resolve("pom.xml").readText()
    val commit = property(pom, "zenbpm.commit")
    // without the registry, which a local tag does not have
    val image = property(pom, "zenbpm.image").substringAfterLast('/')

    val places = mapOf(
      "the header of $CLIENT/zenbpm/api.yaml" to header(repository, "$CLIENT/zenbpm/api.yaml", "#"),
      "the header of $CLIENT/proto/zenbpm.proto" to header(repository, "$CLIENT/proto/zenbpm.proto", "//"),
      "the section '$SECTION' of README.md" to section(repository.root.resolve("README.md").readText()),
    )
    return places.flatMap { (place, text) ->
      listOfNotNull(
        difference(place, "commit", anyCommit.findAll(text), commit),
        difference(place, "image", anyImage.findAll(text), image),
      )
    } + listOfNotNull(difference(COMPOSE, "image", anyImage.findAll(repository.root.resolve(COMPOSE).readText()), image))
  }

  // An old value left beside the new one is as wrong as a missing one.
  private fun difference(place: String, what: String, named: Sequence<MatchResult>, pinned: String): String? {
    val values = named.map { it.value }.toSet()
    return if (values == setOf(pinned)) null else "$place names the $what $values, but the root POM pins '$pinned'"
  }

  private fun header(repository: RepositoryFiles, file: String, marker: String): String =
    repository.root.resolve(file).readLines().takeWhile { it.startsWith(marker) }.joinToString("\n")

  private fun section(readme: String): String {
    check("\n$SECTION\n" in readme) { "README.md has no section '$SECTION'." }
    return readme.substringAfter("\n$SECTION\n").substringBefore("\n## ")
  }

  private fun property(pom: String, name: String): String =
    checkNotNull(Regex("<${Regex.escape(name)}>([^<]+)</").find(pom)) { "The root POM has no property '$name'." }.groupValues[1]
}
