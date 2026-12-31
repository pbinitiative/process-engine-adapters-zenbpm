/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createParentDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class PagesConventionTest {

  @TempDir
  lateinit var directory: Path

  @Test
  fun `the pages for users say what the code, the gaps and the tests of this repository say`() {
    assertThat(PagesConvention(RepositoryFiles.ofThisBuild()).violations()).isEmpty()
  }

  @Test
  fun `a property that is missing in the table is a violation, also when the text names it`() {
    replace(REFERENCE, Regex("(?m)^\\| `correlation.retry-window` .*\n"), "")

    assertThat(page(REFERENCE)).contains("`correlation.retry-window`")
    assertThat(violations()).singleElement().asString().contains("lacks 'correlation.retry-window'")
  }

  /** Somebody who looks for it under its heading finds nothing. */
  @ParameterizedTest
  @ValueSource(strings = ["| Property | Default | Description |", "| Method | Path | Used for |"])
  fun `a table outside its section, or a second one in it, cannot be checked`(head: String) {
    replace(REFERENCE, head, "$head\n|---|---|---|\n\n$head")
    assertThatThrownBy { violations() }.hasMessageContaining("There are 2 tables")

    replace(REFERENCE, "$head\n|---|---|---|\n\n$head", "# Somewhere else\n\n$head")
    assertThatThrownBy { violations() }.hasMessageContaining("There are 0 tables")
  }

  @Test
  fun `a property that does not exist is a violation in the table, in the text and in an example`() {
    replace(REFERENCE, "| `engine.headers` |", "| `engine.head` | none | |\n| `engine.headers` |")
    replace(TESTING, "## Settings", "`service-tasks.lock-times`\n\n## Settings")
    replace(README, "            delivery-strategy: SCHEDULED", "            delivery-strategies: SCHEDULED")

    // A name in the table is found as part of the text as well.
    assertThat(violations()).hasSize(4)
      .anySatisfy { assertThat(it).contains(REFERENCE, "has 'engine.head'") }
      .anySatisfy { assertThat(it).contains(REFERENCE, "names the property 'engine.head'") }
      .anySatisfy { assertThat(it).contains(TESTING, "'service-tasks.lock-times'") }
      .anySatisfy { assertThat(it).contains(README, "'user-tasks.delivery-strategies'") }
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      "`engine.startup-wait` | `1m` ==> `engine.startup-wait` | `2m`",
      "`engine.startup-wait` | `1m` ==> `engine.startup-wait` | none",
      "`engine.headers` | none ==> `engine.headers` | `none`",
      "`engine.headers` | none ==> `engine.headers` | required",
      "`user-tasks.delivery-strategy` | required ==> `user-tasks.delivery-strategy` | none",
    ]
  )
  fun `another default than that of the starter is a violation`(change: String) {
    val (old, new) = change.split(" ==> ")
    replace(REFERENCE, old, new)

    assertThat(violations()).singleElement().asString().contains("default of '${old.substringAfter("`").substringBefore("`")}'")
  }

  @Test
  fun `the settings of process tests are held to the testing module`() {
    replace(TESTING, "`zenbpm.rest-address`, `zenbpm.grpc-address`", "`zenbpm.rest-address`, `zenbpm.address`")
    replace(TESTING, "`PT15S`", "`PT20S`")
    replace(TESTING, "`PT0.1S`", "`PT0.2S`")
    replace(TESTING, "| `false` |", "| `true` |")
    replace(TESTING, "| `user-task-type` |", "| `user-task` |")
    replace(TESTING, "tested against |", "tested against, `latest` |")

    assertThat(violations()).hasSize(7)
      .anySatisfy { assertThat(it).contains("lacks 'zenbpm.grpc-address'") }
      .anySatisfy { assertThat(it).contains("has 'zenbpm.address'") }
      .anySatisfy { assertThat(it).contains("'zenbpm.timeout'", "`PT15S`") }
      .anySatisfy { assertThat(it).contains("'zenbpm.poll-interval'", "`PT0.1S`") }
      .anySatisfy { assertThat(it).contains("'zenbpm.test-mode'", "`false`") }
      .anySatisfy { assertThat(it).contains("'zenbpm.user-task-job-types'", "`user-task-type`") }
      .anySatisfy { assertThat(it).contains("'zenbpm.image'", "says in words") }
  }

  /** Somebody reads its number in another entry, or in another section, and finds nothing about it. */
  @Test
  fun `an open gap needs an entry of its own among the deviations`() {
    replace(REFERENCE, "`CorrelationApiIT`; [$GAP 6][gaps])", "`CorrelationApiIT`)")
    replace(REFERENCE, "**There are no tenants.**", "**There are no tenants.** This is not [$GAP 6][gaps].")
    replace(REFERENCE, "# Message Correlation\n", "# Message Correlation\n\n**Lost.** (`CorrelationApiIT`; [$GAP 6][gaps])\n")

    assertThat(violations()).singleElement().asString().contains("lacks '$GAP 6'")
  }

  @Test
  fun `a gap that is closed, or does not exist, is no deviation`() {
    replace(REFERENCE, "`CorrelationApiIT`; [$GAP 6][gaps])", "`CorrelationApiIT`; [$GAP 6][gaps], [$GAP 8][gaps], [$GAP 99][gaps])")
    replace(TESTING, "## Settings", "$GAP 98.\n\n## Settings")

    assertThat(violations()).hasSize(4)
      .anySatisfy { assertThat(it).contains("Deviations", "has '$GAP 8'") }
      .anySatisfy { assertThat(it).contains("Deviations", "has '$GAP 99'") }
      .anySatisfy { assertThat(it).contains(REFERENCE, "names $GAP 99") }
      .anySatisfy { assertThat(it).contains(TESTING, "names $GAP 98") }
  }

  @Test
  fun `a deviation names its test at its end`() {
    replace(REFERENCE, "(`CorrelationApiIT`; [$GAP 6][gaps])", "`CorrelationApiIT` holds it. ([$GAP 6][gaps])")
    replace(REFERENCE, "(`SignalApiImplTest`, `SignalModelsIT`; [$GAP 1][gaps])", "(`SignalApiImplTest`, `SignalModelsIT`; [$GAP 1][gaps]) That is all.")

    assertThat(violations()).hasSize(3)
      .anySatisfy { assertThat(it).contains("names no test at the end of: **A message that nothing waits for is lost.**") }
      .anySatisfy { assertThat(it).contains("names no test at the end of: **There are no signals.**") }
      .anySatisfy { assertThat(it).contains("lacks '$GAP 1'") }
  }

  @Test
  fun `a test a page names has to exist`() {
    // The class it was renamed to is there, and so is the file. Its text names the old class.
    val test = repository().matching { "EvaluateDecisionApiImplTest.kt" in it.toString() }.single()
    test.writeText(test.readText().replace("class EvaluateDecisionApiImplTest", "/* EvaluateDecisionApiImplTest */ class Renamed"))

    assertThat(violations()).singleElement().asString().contains("'EvaluateDecisionApiImplTest'")
  }

  @Test
  fun `a call the client makes has to be among the calls, and no other`() {
    replace(REFERENCE, "| `POST` | `/v1/messages` |", "| `PUT` | `/v1/messages` |")
    replace(REFERENCE, "# Task Information\n", "# Task Information\n\n`POST /v1/messages`\n")
    replace(REFERENCE, "`ZenBpm/JobStream`", "`ZenBpm/Jobs`")

    assertThat(violations()).hasSize(4)
      .anySatisfy { assertThat(it).contains("lacks 'POST /v1/messages'") }
      .anySatisfy { assertThat(it).contains("has 'PUT /v1/messages'") }
      .anySatisfy { assertThat(it).contains("lacks 'gRPC ZenBpm/JobStream'") }
      .anySatisfy { assertThat(it).contains("has 'gRPC ZenBpm/Jobs'") }
  }

  /** They reach the engine past the client. */
  @Test
  fun `so do the calls that only a process test makes`() {
    replace(TEST_CALLS, "post(\"/system/v1/timers/advance\"", "post(\"/system/v2/timers/advance\"")

    assertThat(violations()).hasSize(2)
      .anySatisfy { assertThat(it).contains("lacks 'POST /system/v2/timers/advance'") }
      .anySatisfy { assertThat(it).contains("has 'POST /system/v1/timers/advance'") }
  }

  @Test
  fun `a call this check cannot read is a violation`() {
    replace("$CLIENT/ZenBpmRestClient.kt", "EngineCall(\"POST\", \"/v1/messages\", HARMFUL)", "EngineCall(\"POST\", messages, HARMFUL)")
    replace(TEST_CALLS, "post(\"/system/v1/timers/advance\"", "post(advance")

    assertThat(violations()).anySatisfy { assertThat(it).startsWith("2 calls have a form") }
  }

  @Test
  fun `a file of the quickstart that changed is a violation on the page that shows it`() {
    replace("$PROJECT/src/main/resources/application.yml", "name: greeting", "name: greetings")
    replace(TESTING, "Map.of(\"name\", \"Kermit\")", "Map.of(\"name\", \"Piggy\")")

    assertThat(violations()).hasSize(2)
      .anySatisfy { assertThat(it).contains(QUICKSTART, "'src/main/resources/application.yml'", "otherwise") }
      .anySatisfy { assertThat(it).contains(TESTING, "'src/test/java/com/example/greeting/GreetingProcessTest.java'", "otherwise") }
  }

  /** The reader would have a project CI has never built. */
  @Test
  fun `a file of the quickstart that no page shows, and one that is only on a page, are violations`() {
    copy.resolve("$PROJECT/src/main/java/com/example/greeting/Helper.java").writeText("class Helper {}\n")
    replace(QUICKSTART, "`src/main/resources/greeting.bpmn`:", "`src/main/resources/hello.bpmn`:")

    assertThat(violations()).hasSize(3)
      .anySatisfy { assertThat(it).contains(QUICKSTART, "lacks 'src/main/java/com/example/greeting/Helper.java'") }
      .anySatisfy { assertThat(it).contains(QUICKSTART, "lacks 'src/main/resources/greeting.bpmn'") }
      .anySatisfy { assertThat(it).contains(QUICKSTART, "has 'src/main/resources/hello.bpmn'") }
  }

  @ParameterizedTest
  @ValueSource(strings = ["# Create the project\n", "# Run it\n"])
  fun `a file shown twice has to be right both times`(place: String) {
    replace(QUICKSTART, place, "`pom.xml`:\n\n```xml\n<project/>\n```\n\n$place")

    assertThat(violations()).singleElement().asString().contains("shows 'pom.xml' otherwise")
  }

  @Test
  fun `a name belongs to the first block behind it`() {
    replace(QUICKSTART, "\n[The reference page](reference-zenbpm.md#configuration-overview)", "\n```yaml\nother: true\n```\n\n[The reference page](reference-zenbpm.md#configuration-overview)")
    assertThat(violations()).isEmpty()

    replace(QUICKSTART, "`pom.xml`:\n", "`pom.xml`:\n\nIt has these lines.\n")

    assertThat(violations()).singleElement().asString().contains("lacks 'pom.xml'")
  }

  @Test
  fun `the versions a reader copies are those that were tried`() {
    replace("pom.xml", "<spring-boot.version>4.1.0<", "<spring-boot.version>4.1.1<")
    replace("pom.xml", "<process-engine-api.version>1.8<", "<process-engine-api.version>1.9<")
    replace("pom.xml", Regex("<revision>[^<]+<"), "<revision>2027.01.1-SNAPSHOT<")

    assertThat(violations()).hasSize(4)
      .anySatisfy { assertThat(it).contains(PROJECT, "Spring Boot 4.1.0", "4.1.1") }
      .anySatisfy { assertThat(it).contains(PROJECT, "of the adapter", "2027.01.1-SNAPSHOT") }
      .anySatisfy { assertThat(it).contains(README, "1.8", "1.9") }
      .anySatisfy { assertThat(it).contains(README, "Spring Boot", "4.1.1") }
  }

  @ParameterizedTest
  @ValueSource(strings = ["2026.12.1", "2027.01.12"])
  fun `the quickstart may name a release`(version: String) {
    nameInTheQuickstart(version)

    assertThat(violations()).isEmpty()
  }

  @ParameterizedTest
  @ValueSource(strings = ["2026.11.1-SNAPSHOT", "2026.1.1", "2026.13.1", "2026.11.01", "1.0"])
  fun `it may name nothing that is no release of this project`(version: String) {
    nameInTheQuickstart(version)

    assertThat(violations()).singleElement().asString().contains("has the version $version of the adapter")
  }

  private fun nameInTheQuickstart(version: String, inReadme: Boolean = !version.endsWith("-SNAPSHOT")) {
    listOf(QUICKSTART, "$PROJECT/pom.xml").forEach { replace(it, Regex("<zenbpm-adapter.version>[^<]+<"), "<zenbpm-adapter.version>$version<") }
    if (inReadme) replace(README, "| `main` |", "| $version |")
  }

  /** Both lead a reader to the version to take. */
  @Test
  fun `the README names the version of the quickstart, and main as long as that is a snapshot`() {
    replace(README, "| `main` |", "| 2026.12.1 |")
    assertThat(violations()).singleElement().asString().contains("README.md", "'2026.12.1'", "'`main`'")

    nameInTheQuickstart("2026.12.2", inReadme = false)
    assertThat(violations()).singleElement().asString().contains("README.md", "'2026.12.1'", "'2026.12.2'")
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      "../GAPS.md", "GAPS.md", "epic.md", "#no-such-heading", "testing-zenbpm.md#no-such-heading",
      "https://github.com/pbinitiative/process-engine-adapters-zenbpm/blob/main/NO.md",
      "https://github.com/pbinitiative/process-engine-adapters-zenbpm/blob/main/README.md#no-such-heading",
    ]
  )
  fun `a link that leads nowhere, or only here, is a violation`(target: String) {
    replace(REFERENCE, "# Decisions\n", "# Decisions\n\n[a link]($target)\n")

    assertThat(violations()).singleElement().asString().contains("links to '$target'")
  }

  @Test
  fun `so is one whose definition leads nowhere, or is not there`() {
    replace(REFERENCE, "/blob/main/GAPS.md", "/blob/main/GAP.md")
    replace(REFERENCE, "# Decisions\n", "# Decisions\n\n[a link][nothing]\n")

    assertThat(violations()).hasSize(2)
      .anySatisfy { assertThat(it).contains("/blob/main/GAP.md', which does not exist") }
      .anySatisfy { assertThat(it).contains("links to 'nothing'") }
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      "testing-zenbpm.md", "testing-zenbpm.md#what-a-test-has-to-know", "#message-correlation", "https://example.com/x#y",
      "https://github.com/pbinitiative/process-engine-adapters-zenbpm/tree/main/examples",
      "https://github.com/pbinitiative/process-engine-adapters-zenbpm/blob/main/README.md#supported-engine",
    ]
  )
  fun `a link that leads somewhere on GitHub and on the site is accepted`(target: String) {
    replace(REFERENCE, "# Decisions\n", "# Decisions\n\n[a link]($target)\n")

    assertThat(violations()).isEmpty()
  }

  @Test
  fun `a page has a title for the site, and nothing that GitHub shows as it is written`() {
    replace(REFERENCE, "---\ntitle: ZenBPM Reference\n---\n", "")
    replace(TESTING, "## Settings", "!!! note\n    A note.\n\n## The Contract\n\n## Settings")

    assertThat(violations()).hasSize(3)
      .anySatisfy { assertThat(it).contains(TESTING, "two headings", "#the-contract") }
      .anySatisfy { assertThat(it).contains(REFERENCE, "title") }
      .anySatisfy { assertThat(it).contains(TESTING, "!!! note") }
  }

  @Test
  fun `what stands in a code block is no heading, no table and no link`() {
    replace(REFERENCE, "# Decisions\n", "```\n# Engine calls\n| Method |\n[x](nowhere.md) `NoSuchTest` $GAP 99\n```\n\n# Decisions\n\n`a[0](nowhere.md)`\n")
    replace(REFERENCE, "| Property | Default", "```\n# Decisions\n```\n\n| Property | Default")

    assertThat(violations()).isEmpty()
  }

  private val copy by lazy {
    val original = RepositoryFiles.ofThisBuild()
    original.matching { true }.forEach { it.copyTo(directory.resolve(original.nameOf(it)).createParentDirectories()) }
    directory
  }

  private fun repository() = RepositoryFiles(copy)

  private fun violations() = PagesConvention(repository()).violations()

  private fun page(file: String) = copy.resolve(file).readText()

  private fun replace(file: String, old: String, new: String) = replace(file, Regex(Regex.escape(old)), Regex.escapeReplacement(new))

  private fun replace(file: String, old: Regex, new: String) {
    assertThat(old.findAll(page(file)).count()).describedAs("$old in $file").isEqualTo(1)
    copy.resolve(file).writeText(page(file).replace(old, new))
  }

  private companion object {
    // Apart from its number, which would be taken for a citation in a source file otherwise.
    const val GAP = "gap"
    const val REFERENCE = PagesConvention.REFERENCE
    const val TESTING = PagesConvention.TESTING
    const val QUICKSTART = PagesConvention.QUICKSTART
    const val README = "README.md"
    const val PROJECT = "examples/quickstart"
    const val TEST_CALLS = "engine-adapter/zenbpm-testing/src/main/kotlin/org/pbinitiative/zenbpm/processengineapi/adapter/testing/TestEngineCalls.kt"
    const val CLIENT = "engine-adapter/zenbpm-client/src/main/kotlin/org/pbinitiative/zenbpm/processengineapi/adapter/client"
  }
}
