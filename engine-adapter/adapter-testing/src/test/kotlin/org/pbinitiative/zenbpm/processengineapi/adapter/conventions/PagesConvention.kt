/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

/**
 * Holds the pages for users to what they speak of: the properties and settings with their defaults, the calls to the engine, the open gaps, the tests they name, the
 * files of the quickstart's project, and where their links lead. Each is read where a reader looks for it, in its table or its section, so that a word somewhere else on the page satisfies nothing. Whether a
 * sentence is true, and whether the test it names proves it, a person has to read.
 */
internal class PagesConvention(private val repository: RepositoryFiles) {

  private val pages: Map<String, MarkdownPage> = PAGES.associateWith(::page)
  private val reference = pages.getValue(REFERENCE)
  private val withReadme = pages + (README to page(README))

  fun violations(): List<String> = properties() + settings() + deviations() + tests() + calls() + project() + versions() + links() + form()

  private fun page(name: String) = MarkdownPage(repository.root.resolve(name).readText())

  // the properties of the starter

  private class Property(val default: String?, val required: Boolean)

  private fun properties(): List<String> {
    val metadata = ObjectMapper().readTree(repository.root.resolve(METADATA).toFile())["properties"].associate { property ->
      val default = property["defaultValue"]?.let { value -> if (value.isArray) value.joinToString(", ") { it.asText() } else value.asText() }
      property["name"].asText().removePrefix(PREFIX) to Property(default, property["description"].asText().startsWith("Required."))
    }
    val described = reference.section("Configuration Overview").table("Property").associate { (name, default) -> name.removeSurrounding("`") to default }

    return difference("the table of properties on $REFERENCE", metadata.keys, described.keys) +
      described.filter { (name, default) -> metadata[name]?.let { !it.isShownAs(default) } ?: false }
        .map { (name, default) -> "$REFERENCE says that the default of '$name' is $default, and the starter says ${metadata.getValue(name).default}" } +
      withReadme.flatMap { (file, page) ->
        (PROPERTY.findAll(page.prose.joinToString("\n")).map { it.groupValues[1] } + page.codeBlocks.filter { it.language == "yaml" }.flatMap { yamlProperties(it.content) })
          .filter { it !in metadata }.map { "$file names the property '$it', which does not exist" }
      }
  }

  /** A value is shown as code. Where there is none, the page says so in words. */
  private fun Property.isShownAs(cell: String): Boolean = if (default != null) cell == "`$default`" else "`" !in cell && required == (cell == "required")

  /** The properties of the adapter a YAML block sets. It knows maps of one value for each line, which is all the pages have. */
  private fun yamlProperties(yaml: String): List<String> {
    val path = mutableListOf<Pair<Int, String>>()
    return yaml.lines().filter { ":" in it }.mapNotNull { line ->
      val indent = line.indexOfFirst { it != ' ' }
      path.removeAll { it.first >= indent }
      path += indent to line.trim().substringBefore(":")
      path.joinToString(".") { it.second }.takeIf { line.substringAfter(":").isNotBlank() && it.startsWith(PREFIX) }?.removePrefix(PREFIX)
    }
  }

  // the settings of process tests

  private fun settings(): List<String> {
    val source = repository.root.resolve(SETTINGS).readText()
    val names = Regex("""const val \w+ = "\$\{PREFIX}([\w-]+)"""").findAll(source).map { "zenbpm.${it.groupValues[1]}" }.toSet()
    val (interval, timeout) = found(Regex("""ProcessTestPollingConfiguration\(Duration\.ofMillis\((\d+)\), Duration\.ofSeconds\((\d+)\)\)"""), source, SETTINGS)
    val described = pages.getValue(TESTING).section("Settings").table("Setting").flatMap { (names, _, default) -> names.split(", ").map { it.removeSurrounding("`") to default } }.toMap()

    val (testMode) = found(Regex("""testMode \?: (true|false)"""), source, SETTINGS)
    val (jobType) = found(Regex("""const val DEFAULT_USER_TASK_JOB_TYPE = "([^"]+)""""), repository.root.resolve(SUBSCRIPTIONS).readText(), SUBSCRIPTIONS)

    val defaults = mapOf(
      "zenbpm.poll-interval" to "`${Duration.ofMillis(interval.toLong())}`", "zenbpm.timeout" to "`${Duration.ofSeconds(timeout.toLong())}`",
      "zenbpm.test-mode" to "`$testMode`", "zenbpm.user-task-job-types" to "`$jobType`",
    )
    return difference("the table of settings on $TESTING", names, described.keys) +
      defaults.filter { (name, default) -> name in described && described[name] != default }
        .map { (name, default) -> "$TESTING says that the default of '$name' is ${described[name]}, and the testing module says $default" } +
      described.filter { (name, default) -> name in names && name !in defaults && "`" in default }
        .map { (name, default) -> "$TESTING says that the default of '$name' is $default, which this check does not know. A default that is no value the page says in words" }
  }

  // the gaps

  private fun deviations(): List<String> {
    val rows = Regex("""(?m)^\| (\d+) \| (.*)$""").findAll(repository.root.resolve("GAPS.md").readText()).associate { it.groupValues[1] to it.groupValues[2] }
    check(rows.isNotEmpty()) { "GAPS.md has no row." }
    val open = rows.filterValues { !it.startsWith("*Closed") }.keys
    // An entry says at its end what holds it. A gap or a test in the middle of its text is no more than a mention.
    val entries = reference.section("Deviations").prose.filter { it.startsWith("**") }
    val ends = entries.associateWith { Regex("""\(((?:[^()]|\([^()]*\))*)\)$""").find(it)?.groupValues?.get(1).orEmpty() }

    return difference("the section 'Deviations' of $REFERENCE", open.map { "gap $it" }.toSet(), ends.values.flatMap(::gaps).toSet()) +
      ends.filter { (entry, end) -> !TEST.containsMatchIn(end) && "no test holds it" !in entry }.keys.map { "$REFERENCE names no test at the end of: $it" } +
      withReadme.flatMap { (file, page) -> gaps(page.prose.joinToString("\n")).filter { it.removePrefix("gap ") !in rows }.map { "$file names $it, which GAPS.md does not have" } }
  }

  private fun gaps(text: String): Set<String> = Regex("""\bgap \d+""", RegexOption.IGNORE_CASE).findAll(text).map { it.value.lowercase() }.toSet()

  // the tests

  private fun tests(): List<String> {
    val classes = repository.matching { file -> file.isSource() && Regex("""\bclass ${file.nameWithoutExtension}\b""").containsMatchIn(file.readText()) }.map { it.nameWithoutExtension }.toSet()
    return withReadme.flatMap { (file, page) ->
      TEST.findAll(page.prose.joinToString("\n")).map { it.groupValues[1] }.filter { it !in classes }.map { "$file names the test '$it', which does not exist" }
    }
  }

  private fun Path.isSource() = name.endsWith(".kt") || name.endsWith(".java")

  // the calls to the engine

  private fun calls(): List<String> {
    val sources = repository.withExtension("kt").filter { repository.nameOf(it).startsWith("$CLIENT/kotlin/") }.joinToString("\n") { it.readText() }
    // What only a process test calls goes past the client.
    val ofTests = repository.root.resolve(TEST_CALLS).readText()
    val calls = (Regex("""EngineCall\("([A-Z]+)", "([^"]+)"""").findAll(sources).map { it.groupValues[1] to it.groupValues[2] } +
      Regex("""\bpost\("([^"]+)"""").findAll(ofTests).map { "POST" to it.groupValues[1] })
      .map { (verb, path) -> "$verb ${path.replace(Regex("""\$\{[^}]*}|\$\w+"""), "{}")}" }.toSet()
    // A call in a form this check cannot read would be missing on the page, and nobody would notice.
    val unread = Regex("""(?<!class )EngineCall\((?!"[A-Z]+", ")""").findAll(sources).count() + Regex("""(?<!fun )\bpost\((?!")""").findAll(ofTests).count()
    val (service, method) = found(Regex("""service (\w+) \{\s*rpc (\w+)\("""), repository.root.resolve("$CLIENT/proto/zenbpm.proto").readText(), "the copy of zenbpm.proto")

    // A parameter is "{}" on both sides, whatever the code calls it.
    val described = reference.section("Engine calls").table("Method").map { (verb, path) -> "${verb.removeSurrounding("`")} ${path.removeSurrounding("`").replace(Regex("""\{\w+}"""), "{}")}" }
    return difference("the table of calls on $REFERENCE", calls + "gRPC $service/$method", described.toSet()) +
      listOfNotNull("$unread calls have a form in which this check finds no method and no path".takeIf { unread > 0 })
  }

  // the project of the quickstart, which CI builds and runs

  /** Whoever follows the page has to get what CI has built, so a page shows each file in full. */
  private fun project(): List<String> {
    val files = repository.matching { repository.nameOf(it).startsWith("$PROJECT/") }.associate { repository.nameOf(it).removePrefix("$PROJECT/") to it.readText().replace(LICENCE_HEADER, "") }
    check(files.isNotEmpty()) { "There is no project in $PROJECT." }
    return listOf(QUICKSTART to files.filterKeys { !it.startsWith(TESTS) }, TESTING to files.filterKeys { it.startsWith(TESTS) }).flatMap { (page, wanted) ->
      val shown = pages.getValue(page).codeBlocks.filter { it.file != null }.groupBy({ it.file!! }, { it.content })
      difference("the files shown on $page", wanted.keys, shown.keys) +
        shown.filter { (file, contents) -> file in wanted && contents.any { it != wanted[file] } }.keys.map { "$page shows '$it' otherwise than it is in $PROJECT" }
    }
  }

  /** A version nobody tried, or one that was never there, is what a reader copies first. */
  private fun versions(): List<String> {
    val root = repository.root.resolve("pom.xml").readText()
    val project = repository.root.resolve("$PROJECT/pom.xml").readText()
    val (springBoot) = found(Regex("<spring-boot.version>([^<]+)<"), root, "the root POM")
    val (api) = found(Regex("<process-engine-api.version>([^<]+)<"), root, "the root POM")
    val (revision) = found(Regex("<revision>([^<]+)<"), root, "the root POM")
    val (projectSpringBoot) = found(Regex("<artifactId>spring-boot-starter-parent</artifactId>\\s*<version>([^<]+)<"), project, "the POM in $PROJECT")
    val (projectAdapter) = found(Regex("<zenbpm-adapter.version>([^<]+)<"), project, "the POM in $PROJECT")
    // As long as nothing is released the quickstart names the snapshot, which is what main has.
    val adapter = if (projectAdapter.endsWith("-SNAPSHOT")) "`main`" else projectAdapter
    val row = withReadme.getValue(README).table("Adapter").first()

    return listOfNotNull(
      "$PROJECT has Spring Boot $projectSpringBoot, and the root POM $springBoot".takeIf { projectSpringBoot != springBoot },
      "$PROJECT has the version $projectAdapter of the adapter, which is neither a release nor the $revision of this build".takeIf { projectAdapter != revision && !RELEASE.matches(projectAdapter) },
      "$README names '${row[0]}' of the adapter, and $PROJECT leads to '$adapter'".takeIf { row[0] != adapter },
      "$README says that the adapter has version ${row[2]} of the API, and the root POM says $api".takeIf { row[2] != api },
      "$README says '${row[3]}' of Spring Boot, and the root POM has $springBoot".takeIf { !row[3].endsWith("tried with $springBoot") },
    )
  }

  // the links

  private fun links(): List<String> = pages.flatMap { (file, page) -> page.links.mapNotNull { target -> broken(page, target)?.let { "$file links to '$target', $it" } } }

  /** The site of the Process Engine API takes these pages alone, so everything else has to be named in full. */
  private fun broken(page: MarkdownPage, target: String): String? {
    val file = target.substringBefore("#")
    val anchor = target.substringAfter("#", "")
    val named = when {
      file.isEmpty() -> return missingAnchor(page, anchor)
      "docs/$file" in pages -> repository.root.resolve("docs").resolve(file)
      file.startsWith(ON_MAIN) -> repository.root.resolve(file.removePrefix(ON_MAIN).substringAfter("/main/"))
      Regex("https?://.+").matches(file) -> return null
      else -> return "which is none of these pages and no address in full"
    }
    return when {
      !named.exists() -> "which does not exist"
      anchor.isEmpty() -> null
      else -> missingAnchor(MarkdownPage(named.readText()), anchor)
    }
  }

  private fun missingAnchor(page: MarkdownPage, anchor: String) = "whose heading does not exist".takeIf { anchor !in page.anchors }

  // the form: people read the pages on GitHub first

  private fun form(): List<String> = pages.flatMap { (file, page) ->
    listOfNotNull("$file does not begin with a title between two lines of dashes".takeIf { !Regex("""---\ntitle: \S.*\n---\n(?s:.*)""").matches(page.prose.joinToString("\n")) }) +
      page.anchors.groupBy { it }.filterValues { it.size > 1 }.keys.map { "$file has two headings a link names '#$it'" } +
      page.prose.filter { Regex("""\s*(!!!|\?\?\?\+?|===) .*""").matches(it) }.map { "$file has a line only MkDocs understands: $it" }
  }

  private fun difference(place: String, wanted: Set<String>, found: Set<String>): List<String> =
    (wanted - found).map { "$place lacks '$it'" } + (found - wanted).map { "$place has '$it', which does not exist" }

  private fun found(regex: Regex, text: String, place: String): List<String> =
    checkNotNull(regex.find(text)) { "$place does not have what this check reads there: $regex" }.groupValues.drop(1)

  companion object {
    const val REFERENCE = "docs/reference-zenbpm.md"
    const val TESTING = "docs/testing-zenbpm.md"
    const val QUICKSTART = "docs/quickstart-zenbpm.md"
    private const val README = "README.md"
    private val PAGES = listOf(REFERENCE, TESTING, QUICKSTART)

    private const val PREFIX = "dev.bpm-crafters.process-api.adapter.zenbpm."
    private const val METADATA = "engine-adapter/zenbpm-spring-boot-starter/src/main/resources/META-INF/spring-configuration-metadata.json"
    private const val SETTINGS = "engine-adapter/zenbpm-testing/src/main/kotlin/org/pbinitiative/zenbpm/processengineapi/adapter/testing/ZenBpmProcessTestSettings.kt"
    private const val SUBSCRIPTIONS = "engine-adapter/zenbpm-core/src/main/kotlin/org/pbinitiative/zenbpm/processengineapi/adapter/task/ZenBpmTaskSubscriptionApiImpl.kt"
    private const val TEST_CALLS = "engine-adapter/zenbpm-testing/src/main/kotlin/org/pbinitiative/zenbpm/processengineapi/adapter/testing/TestEngineCalls.kt"
    private const val CLIENT = "engine-adapter/zenbpm-client/src/main"
    private const val PROJECT = "examples/quickstart"
    private const val TESTS = "src/test/"
    private const val ON_MAIN = "https://github.com/pbinitiative/process-engine-adapters-zenbpm/"

    private val PROPERTY = Regex("""`((?:engine|service-tasks|user-tasks|correlation)\.[\w.-]+)`""")
    private val RELEASE = Regex("""\d{4}\.(0[1-9]|1[0-2])\.[1-9]\d*""")
    private val LICENCE_HEADER = Regex("""\A/\*[^/]*\*/\n""")
    private val TEST = Regex("""`(\w+(?:Test|IT))`""")
  }
}
