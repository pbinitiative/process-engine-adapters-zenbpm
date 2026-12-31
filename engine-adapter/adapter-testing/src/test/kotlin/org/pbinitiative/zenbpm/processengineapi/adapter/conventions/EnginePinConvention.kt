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
 * for people, and the compose file of the example and the command of the quickstart start its image. This holds them to the POM. It checks what the copies say
 * they are; what they contain is checked by `bin/check-engine-copies.sh`, see decision 4 in the repository's DECISIONS.md.
 */
internal object EnginePinConvention {

  private const val CLIENT = "engine-adapter/zenbpm-client/src/main"
  private const val COMPOSE = "examples/java-zenbpm/docker-compose.yaml"
  private const val QUICKSTART = "docs/quickstart-zenbpm.md"
  private const val SECTION = "## Supported engine"

  private val anyCommit = Regex("""\b[0-9a-f]{40}\b""")
  // a tag may contain a dot, but the dot behind it ends the sentence
  private val anyImage = Regex("""\bzenbpm(?::\w(?:[\w.-]*\w)?|@sha256:[0-9a-f]{64})""")
  // the last word of the command: "zenbpm" is also the name of the container, and the prefix of what a model says to the engine
  private val imageToRun = Regex("""(?m)(?<=^docker run .{1,300} )\S+$""")
  private val imageOfAService = Regex("""(?m)(?<=^    image: )\S+""")

  fun violations(repository: RepositoryFiles): List<String> {
    val pom = repository.root.resolve("pom.xml").readText()
    val commit = property(pom, "zenbpm.commit")
    val started = property(pom, "zenbpm.image")
    // without the registry, which a local tag does not have
    val image = started.substringAfterLast('/')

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
    } + listOfNotNull(
      difference(COMPOSE, "image", imagesOfTheEngine(repository.root.resolve(COMPOSE).readText()), started),
      difference("the command on $QUICKSTART", "image", imageToRun.findAll(repository.root.resolve(QUICKSTART).readText()), started),
    )
  }

  // Of the service with the engine alone: the pin in a comment or at another service starts nothing.
  private fun imagesOfTheEngine(compose: String): Sequence<MatchResult> {
    val service = compose.substringAfter("\n  zenbpm:\n", "").lineSequence().takeWhile { it.isBlank() || it.startsWith("   ") }.joinToString("\n")
    return imageOfAService.findAll(service)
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
