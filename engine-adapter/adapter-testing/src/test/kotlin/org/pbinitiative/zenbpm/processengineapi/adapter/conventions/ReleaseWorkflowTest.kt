/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.FileSystems
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * What the workflows promise of a release and of the snapshots, and what no run shows before the first release: that nothing is published without the checks, the
 * tests and a reviewer, and that the secrets reach the one job that needs them. The steps themselves are tested by [ReleaseScriptTest], and by the dry run.
 */
internal class ReleaseWorkflowTest {

  private val repository = RepositoryFiles.ofThisBuild()
  private val workflows = repository.withExtension("yml", "yaml").filter { repository.nameOf(it).startsWith(".github/workflows/") }.associate { repository.nameOf(it).substringAfterLast("/") to yaml(it) }
  private val release = workflows.getValue("release.yml")
  private val stage = release["jobs"]["stage"]
  private val publish = release["jobs"]["publish"]
  private val snapshots = workflows.getValue("checks.yml")["jobs"]["snapshots"]
  private val pom = repository.root.resolve("pom.xml").readText()

  @Test
  fun `a release begins with a pushed tag, and any other run is a dry run`() {
    assertThat(release["on"].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("push", "pull_request", "workflow_dispatch")
    assertThat(release["on"]["push"]).isEqualTo(yaml("tags: ['20*']"))
    assertThat(publish["if"].asText()).isEqualTo("github.event_name == 'push' && startsWith(github.ref, 'refs/tags/20')")
    assertThat(step(stage, "Refuse a release that must not be")["if"].asText()).isEqualTo("github.event_name == 'push'")
    assertThat(step(stage, "Rehearse the refusals")["if"].asText()).isEqualTo("github.event_name != 'push'")
  }

  /** The ruleset of main requires the check of that name, and a second one could stand in for it. */
  @Test
  fun `one job alone is named build`() {
    val named = workflows.flatMap { (file, workflow) -> workflow["jobs"].properties().map { (id, job) -> Triple(file, id, job["name"]?.asText()) } }
      .filter { (_, id, name) -> id == "build" || name.orEmpty().contains("build") }

    assertThat(named).containsExactly(Triple("checks.yml", "build", "build"))
  }

  @Test
  fun `a pull request that changes what a release runs starts the dry run`() {
    val patterns = release["on"]["pull_request"]["paths"].map { it.asText() }
    val files = repository.matching { true }.map(repository::nameOf)
    val matchers = patterns.associateWith { FileSystems.getDefault().getPathMatcher("glob:$it") }

    assertThat(matchers.filterValues { matcher -> files.none { matcher.matches(Path.of(it)) } }.keys).describedAs("patterns that match no file").isEmpty()
    // A step runs a script itself, or with an action of this repository. The scripts these start in turn are named in them.
    val actions = (stage["steps"] + publish["steps"]).mapNotNull { it["uses"]?.asText() }.filter { it.startsWith("./") }.map { repository.root.resolve("$it/action.yml").readText() }
    assertThat(actions).isNotEmpty()
    val started = generateSequence(scripts(commands(stage) + commands(publish) + actions)) { found -> (found + scripts(found.map { repository.root.resolve(it).readText() })).takeIf { it != found } }.last()
    assertThat(started).contains("bin/release.sh", "bin/check-published.py", "bin/build-engine-image.sh")
    assertThat(started.filter { file -> matchers.values.none { it.matches(Path.of(file)) } }).describedAs("scripts whose change starts no dry run").isEmpty()
  }

  @Test
  fun `every check comes before the build, and in an earlier job than the one that publishes`() {
    val names = stage["steps"].mapNotNull { it["name"]?.asText() }

    assertThat(CHECKS.map { "bin/release.sh $it" }).allSatisfy { assertThat(step(stage, "Refuse a release that must not be")["run"].asText()).contains(it) }
    assertThat(names.indexOf("Refuse a release that must not be")).isLessThan(names.indexOf("Build, test and stage the release"))
    assertThat(publish["needs"].asText()).isEqualTo("stage")
    assertThat(publish["environment"].asText()).isEqualTo("release")
    // GitHub creates an environment that does not exist when a job names it.
    assertThat(jobs().filterValues { it.has("environment") }.keys).containsExactly("publish")
    assertThat(jobs().values.flatMap { it["steps"] }.filter { it.has("continue-on-error") }).isEmpty()
  }

  /** Once the reason is gone the dry run fails on it, but only when somebody changes the release. This says so with the change itself. */
  @Test
  fun `a dry run expects the engine to refuse as long as no engine release is pinned`() {
    val expected = step(stage, "Rehearse the refusals")["env"]["BEFORE_THE_FIRST_RELEASE"].asText().split(" ")

    assertThat(expected.contains("engine")).isEqualTo(!pom.contains("<zenbpm.image>ghcr.io/pbinitiative/zenbpm@sha256:"))
  }

  @Test
  fun `what was staged is what is published`() {
    val handedOn = stage["steps"].single { it["uses"]?.asText().orEmpty().startsWith("actions/upload-artifact") && it["with"]["name"].asText() == "release" }["with"]
    val taken = publish["steps"].single { it["uses"]?.asText().orEmpty().startsWith("actions/download-artifact") }["with"]

    assertThat(taken["name"]).isEqualTo(handedOn["name"])
    assertThat(taken["path"]).isEqualTo(handedOn["path"])
    assertThat(commands(publish).filter { "release.sh" in it }).containsExactly("bin/release.sh bundle \"\$RUNNER_TEMP/release\"", "bin/release.sh upload \"\$RUNNER_TEMP/release\"")
  }

  /** A plugin of the build could read them. */
  @Test
  fun `the secrets reach the one job that runs no Maven`() {
    val withSecrets = jobs().filterValues { "secrets." in it.toString() }

    assertThat(withSecrets.keys).containsExactly("publish")
    assertThat(commands(publish)).noneMatch { "mvn" in it || "stage" in it }
    assertThat(workflows.values.map { it["env"] }).containsOnlyNulls()
  }

  @Test
  fun `a job may write only what it publishes`() {
    assertThat(workflows.values.map { it["permissions"] }).allSatisfy { assertThat(it).isEqualTo(yaml("contents: read")) }
    assertThat(jobs().mapValues { (_, job) -> job["permissions"]?.properties()?.filter { it.value.asText() == "write" }?.map { it.key }.orEmpty() }.filterValues { it.isNotEmpty() })
      .isEqualTo(mapOf("publish" to listOf("contents"), "snapshots" to listOf("packages")))
  }

  @Test
  fun `snapshots are published for main alone, behind the tests`() {
    assertThat(snapshots["needs"].asText()).isEqualTo("build")
    assertThat(snapshots["if"].asText()).isEqualTo("github.event_name == 'push' && github.ref == 'refs/heads/main' && github.repository == 'pbinitiative/process-engine-adapters-zenbpm'")
    assertThat(commands(snapshots)).containsExactly("bin/publish-snapshots.sh")
  }

  /** By default GitHub drops the run that waits when another one comes. The one dropped could be that of the newest commit, since builds do not end in the order in which they began. */
  @Test
  fun `snapshots are published one after another, and no run is cancelled or dropped`() {
    assertThat(snapshots["concurrency"]).isEqualTo(yaml("{group: snapshots, cancel-in-progress: false, queue: max}"))
  }

  /** The name of the cache is that of the POMs, and what is saved first stays. The other jobs keep next to nothing in the local repository. */
  @Test
  fun `the build alone fills the cache of Maven`() {
    val filling = jobs().filterValues { job -> job["steps"].any { it["with"]?.get("cache")?.asText() == "maven" && it["with"]["cache-read-only"]?.asBoolean() != true } }

    assertThat(filling.keys).containsExactly("build")
  }

  @Test
  fun `the build can upload snapshots only, with the credentials of the job`() {
    val management = checkNotNull(Regex("(?s)<distributionManagement>(.*)</distributionManagement>").find(pom)).groupValues[1]
    val java = snapshots["steps"].single { it["uses"]?.asText().orEmpty().startsWith("actions/setup-java") }["with"]
    val (id, url) = checkNotNull(Regex("(?s)^\\s*<snapshotRepository>\\s*<id>(.*)</id>\\s*<url>(.*)</url>\\s*</snapshotRepository>\\s*$").find(management)).destructured

    assertThat(java["server-id"].asText()).isEqualTo(id)
    assertThat(url).startsWith(java["mvn-server-repository-origins"].asText().removePrefix("$id:") + "/")
    assertThat(repository.matching { it.toString().endsWith("pom.xml") }.filter { "<snapshotRepository>" in it.readText() || "<altDeploymentRepository>" in it.readText() }).containsExactly(repository.root.resolve("pom.xml"))
  }

  private fun jobs(): Map<String, JsonNode> = workflows.values.flatMap { it["jobs"].properties() }.associate { it.key to it.value }

  private fun step(job: JsonNode, name: String): JsonNode = job["steps"].single { it["name"]?.asText() == name }

  private fun commands(job: JsonNode): List<String> = job["steps"].mapNotNull { it["run"]?.asText()?.trim() }

  private fun scripts(texts: Collection<String>): Set<String> = texts.flatMap { text -> SCRIPT.findAll(text.lines().filterNot { it.startsWith("#") }.joinToString("\n")).map { it.value } }.toSet()

  private fun yaml(file: Path): JsonNode = yaml(file.readText())

  private fun yaml(text: String): JsonNode = YAMLMapper().readTree(text)

  private companion object {
    val CHECKS = listOf("documents", "source", "approval", "engine", "notes")
    val SCRIPT = Regex("""bin/[\w-]+\.(sh|py)""")
  }
}
