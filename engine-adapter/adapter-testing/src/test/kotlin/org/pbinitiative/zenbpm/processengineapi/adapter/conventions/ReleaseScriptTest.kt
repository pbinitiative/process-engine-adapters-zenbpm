/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Nothing runs the refusals of `bin/release.sh` before a tag is pushed, which is the one run that must not get them wrong. So each command runs here against programs
 * that stand in for git, curl, the GitHub CLI and the build and answer as GitHub, the registry of the engine and Maven Central do. No test reaches any of these. Where it is
 * about the keys, gpg itself makes and checks the signatures, with keys that live as long as their test.
 */
internal class ReleaseScriptTest {

  @TempDir
  lateinit var directory: Path

  private val adapter by lazy { directory.resolve("adapter") }
  private val standIns by lazy { directory.resolve("stand-ins") }
  private val release by lazy { directory.resolve("release") }

  @BeforeEach
  fun `copy the scripts and write the stand-ins`() {
    val root = RepositoryFiles.ofThisBuild().root
    listOf("bin/release.sh", "bin/published-artifacts.sh", "pom.xml", "examples/quickstart/pom.xml").forEach {
      Files.copy(root.resolve(it), adapter.resolve(it).createParentDirectories(), COPY_ATTRIBUTES)
    }
    STAND_INS.forEach { (name, script) -> program(standIns.resolve(name), script) }
    program(adapter.resolve("bin/stage-artifacts.sh"), "echo \"$*\" >>\"\$STAND_INS/stage.calls\"")
  }

  // the version

  @ParameterizedTest
  @ValueSource(strings = ["2026.12.1", "2027.01.30"])
  fun `a tag is the version it releases`(tag: String) {
    assertThat(run("version", tag)).isEqualTo(Run(0, "$tag\n"))
  }

  @ParameterizedTest
  @ValueSource(strings = ["v2027.01.1", "2027.1.1", "2027.01.01", "2027.13.1", "2027.00.1", "2027.01.0", "2027.01.1-SNAPSHOT", "2027.01", "2027.01.1.1", "27.01.1", "20"])
  fun `a tag of another form releases nothing`(tag: String) {
    assertRefused(run("version", tag), "named YYYY.MM.N", "This one is '$tag'.")
  }

  /** The snapshots lead to 2027.01.2. */
  @ParameterizedTest
  @CsvSource("2027.01.2-SNAPSHOT, 2027.01.2", "2027.01.1, 2027.01.2", "2027.01.2, 2027.01.2", "2027.01.10, 2027.01.10", "2027.02.1, 2027.02.1")
  fun `without a tag it is the one the documents name, unless that is released already`(named: String, next: String) {
    snapshotsLeadTo("2027.01.2")
    theQuickstartNames(named)

    assertThat(run("version")).isEqualTo(Run(0, "$next\n"))
  }

  // the documents

  @ParameterizedTest
  @ValueSource(strings = ["2027.01.2", "2027.01.10", "2027.11.1"])
  fun `the version the quickstart names is released`(version: String) {
    snapshotsLeadTo("2027.01.2")
    theQuickstartNames(version)

    assertThat(run("documents", version)).isEqualTo(Run(0, "The quickstart names $version.\n"))
  }

  @Test
  fun `another version than the quickstart names is refused, and one that is older than the snapshots`() {
    snapshotsLeadTo("2027.01.10")
    theQuickstartNames("2027.01.9")

    assertRefused(run("documents", "2027.01.10"), "to take the version '2027.01.9', and this release would be '2027.01.10'")
    assertRefused(run("documents", "2027.01.9"), "lead to 2027.01.10 already, and 2027.01.9 is older")
  }

  // the commit

  @ParameterizedTest
  @ValueSource(strings = ["identical", "behind"])
  fun `a commit of main is released`(status: String) {
    assertThat(run("source", "COMPARED" to status)).isEqualTo(Run(0, "The commit $COMMIT is on main.\n"))
    assertThat(calls("gh")).containsExactly("api repos/$REPOSITORY/compare/main...$COMMIT")
  }

  @ParameterizedTest
  @ValueSource(strings = ["ahead", "diverged", ""])
  fun `a commit that is not on main, or that GitHub does not know, is refused`(status: String) {
    assertRefused(run("source", "COMPARED" to status), "The commit $COMMIT is not on main")
  }

  /** It is not a refusal either, or a dry run would take it for the one it expects. */
  @ParameterizedTest
  @ValueSource(strings = ["source", "approval", "notes 2027.01.1 /dev/null"])
  fun `where GitHub gives no answer, the tag is not blamed`(command: String) {
    val run = run(*command.split(" ").toTypedArray(), "GH_FAILS" to "gh: API rate limit exceeded (HTTP 403)")

    assertThat(run.status).isEqualTo(1)
    assertThat(run.output).contains("Nothing is wrong with the tag: run the job again.", "API rate limit exceeded")
  }

  @Test
  fun `nor where it stops answering in between`() {
    val approval = run("approval", "ENVIRONMENT" to "1 false true", "GH_FAILS_FOR" to "deployment-branch-policies")
    val notes = run("notes", "2027.01.1", "/dev/null", "TAG_OBJECT" to "tag 0123abcd", "GH_FAILS_FOR" to "git/tags")

    assertThat(listOf(approval, notes)).allSatisfy {
      assertThat(it.status).isEqualTo(1)
      assertThat(it.output).contains("Nothing is wrong with the tag: run the job again.")
    }
  }

  // the approval

  @Test
  fun `an environment with a reviewer, no way past it and tags of a release only is accepted`() {
    assertThat(run("approval", "ENVIRONMENT" to "3 false true")).isEqualTo(Run(0, "A release waits for the approval of a reviewer of the environment 'release'.\n"))
    assertThat(calls("gh")).containsExactly(
      "api repos/$REPOSITORY/environments/release",
      "api repos/$REPOSITORY/environments/release/deployment-branch-policies?per_page=100",
    )
  }

  @ParameterizedTest
  @CsvSource(
    delimiter = '|',
    value = [
      "''|tag 20*|This repository has no environment 'release'. GitHub would create it without any rule",
      "0 false true|tag 20*|names no required reviewer",
      "1 true true|tag 20*|lets an administrator publish a release past its reviewers",
      "1 false false|tag 20*|It is open to: every branch and tag.",
      "1 false true|branch main, tag 20*|It is open to: branch main, tag 20*.",
      "1 false true|tag *|It is open to: tag *.",
      "1 false true|tag 20* and more|It is open to: tag 20* and more.",
      "1 false true|none|It is open to: nothing.",
    ],
  )
  fun `an environment that lets a release through without an approval, or is open to more, is refused`(environment: String, openTo: String, expected: String) {
    assertRefused(run("approval", "ENVIRONMENT" to environment, "OPEN_TO" to openTo), expected)
  }

  // the engine

  @Test
  fun `an engine release is accepted with the commit of its tag and the digest of its image`() {
    pin("v1.12.0", RELEASED_COMMIT, RELEASED_IMAGE)

    assertThat(run("engine", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/v1.12.0"))
      .isEqualTo(Run(0, "The engine pin is the engine release v1.12.0: commit $RELEASED_COMMIT, image $RELEASED_IMAGE.\n"))
    assertThat(calls("git")).containsExactly("ls-remote https://github.com/pbinitiative/zenbpm.git refs/tags/v1.12.0 refs/tags/v1.12.0^{}")
    assertThat(calls("curl").last()).endsWith("https://ghcr.io/v2/pbinitiative/zenbpm/manifests/v1.12.0")
  }

  @Test
  fun `of an annotated tag the commit it points at is compared`() {
    pin("v1.12.0", RELEASED_COMMIT, RELEASED_IMAGE)

    assertThat(run("engine", "LS_REMOTE" to "$COMMIT\trefs/tags/v1.12.0\n$RELEASED_COMMIT\trefs/tags/v1.12.0^{}").status).isEqualTo(0)
  }

  /** The engine built from a branch reports the version of the last release, so the version alone proves nothing. */
  @Test
  fun `a commit the tag does not point at is refused`() {
    pin("v1.12.0", COMMIT, RELEASED_IMAGE)

    assertRefused(run("engine", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/v1.12.0"), "points at the commit $RELEASED_COMMIT, and 'zenbpm.commit' of the root pom.xml is '$COMMIT'")
  }

  @Test
  fun `another image than that of the tag is refused`() {
    pin("v1.12.0", RELEASED_COMMIT, "zenbpm:9b8a0f02b029")

    assertRefused(run("engine", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/v1.12.0"), "is $RELEASED_IMAGE, and 'zenbpm.image' of the root pom.xml is 'zenbpm:9b8a0f02b029'")
  }

  @ParameterizedTest
  @ValueSource(strings = ["v1.12.0-rc1", "1.12.0", "main"])
  fun `a version that names no release is refused`(version: String) {
    pin(version, RELEASED_COMMIT, RELEASED_IMAGE)

    assertRefused(run("engine"), "is '$version', which names no engine release")
    assertThat(calls("git")).isEmpty()
  }

  @Test
  fun `a release the engine does not have is refused, and one whose image nobody finds is no answer`() {
    pin("v9.9.9", RELEASED_COMMIT, RELEASED_IMAGE)

    assertRefused(run("engine", "LS_REMOTE" to ""), "The engine has no tag 'v9.9.9'")
    assertThat(run("engine", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/v9.9.9", "DIGEST" to "")).satisfies({
      assertThat(it.status).isEqualTo(1)
      assertThat(it.output).contains("The registry named no image ghcr.io/pbinitiative/zenbpm:v9.9.9.")
    })
    assertThat(run("engine", "GIT_FAILS" to "yes")).satisfies({
      assertThat(it.status).isEqualTo(1)
      assertThat(it.output).contains("could not be read")
    })
  }

  // the notes

  @Test
  fun `the notes are the message of the annotated tag, without its signature`() {
    val notes = directory.resolve("notes.md")
    val message = "The first release.\n\n- all of it\n-----BEGIN PGP SIGNATURE-----\nabc\n-----END PGP SIGNATURE-----"

    assertThat(run("notes", "2027.01.1", "$notes", "TAG_OBJECT" to "tag 0123abcd", "TAG_MESSAGE" to message).status).isEqualTo(0)
    assertThat(notes.readText()).isEqualTo("The first release.\n\n- all of it\n")
    assertThat(calls("gh")).containsExactly("api repos/$REPOSITORY/git/ref/tags/2027.01.1", "api repos/$REPOSITORY/git/tags/0123abcd")
  }

  @Test
  fun `a tag that is missing, lightweight or without a message is refused`() {
    val notes = "${directory.resolve("notes.md")}"

    assertRefused(run("notes", "2027.01.1", notes), "This repository has no tag '2027.01.1' on GitHub")
    assertRefused(run("notes", "2027.01.1", notes, "TAG_OBJECT" to "commit 0123abcd"), "is a lightweight one")
    assertRefused(run("notes", "2027.01.1", notes, "TAG_OBJECT" to "tag 0123abcd", "TAG_MESSAGE" to "  "), "is empty")
  }

  // the refusals of a dry run

  @Test
  fun `a dry run is green when exactly the expected checks refuse, and says so in the summary`() {
    val summary = directory.resolve("summary.md")
    val run = run("refusals", "2027.01.1", "source", "approval", "engine", "notes", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/x", "GITHUB_STEP_SUMMARY" to "$summary")

    assertThat(run.status).describedAs(run.output).isEqualTo(0)
    assertThat(summary.readText()).contains(
      "`documents` refuses, as it does until a change names the release.", "is not on main", "`source` refuses, as expected.", "has no environment 'release'",
      "`approval` refuses, as expected.", "The engine pin is no engine release", "`engine` refuses, as expected.", "has no tag '2027.01.1'", "`notes` refuses, as expected.",
    )
  }

  @Test
  fun `on main, with everything in place, nothing but the missing tag refuses`() {
    snapshotsLeadTo("2027.01.1")
    theQuickstartNames("2027.01.1")
    val ready = arrayOf("COMPARED" to "identical", "ENVIRONMENT" to "1 false true", "LS_REMOTE" to "${pinned("commit")}\trefs/tags/x")
    replace("pom.xml", Regex("<zenbpm.image>.*</zenbpm.image>"), "<zenbpm.image>$RELEASED_IMAGE</zenbpm.image>")

    val run = run("refusals", "2027.01.1", "notes", *ready)

    assertThat(run.status).describedAs(run.output).isEqualTo(0)
    assertThat(run.output).contains("`documents` has nothing against", "`source` has nothing against", "`approval` has nothing against", "`engine` has nothing against", "`notes` refuses, as expected.")
  }

  /** The check has stopped working, or its reason is gone and the list is out of date. */
  @Test
  fun `an expected refusal that does not come is a failure`() {
    val run = run("refusals", "2027.01.1", "source", "approval", "engine", "notes", "COMPARED" to "identical", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/x")

    assertThat(run.status).isEqualTo(1)
    assertThat(run.output).contains("`source` does not refuse any more", "Not as expected: source.")
  }

  @Test
  fun `a refusal nobody expects is a failure`() {
    val run = run("refusals", "2027.01.1", "source", "engine", "notes", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/x")

    assertThat(run.status).isEqualTo(1)
    assertThat(run.output).contains("`approval` refuses, and nobody expects it.", "Not as expected: approval.")
  }

  @Test
  fun `no answer is not the expected refusal`() {
    val run = run("refusals", "2027.01.1", "source", "approval", "engine", "notes", "GH_FAILS" to "HTTP 500", "LS_REMOTE" to "$RELEASED_COMMIT\trefs/tags/x")

    assertThat(run.status).isEqualTo(1)
    assertThat(run.output).contains("`source` came to no answer.", "Not as expected: source approval notes.")
  }

  // the build

  @Test
  fun `the build stages the version of the release, with every test`() {
    assertThat(run("stage", "2027.01.1", "$release").status).isEqualTo(0)

    assertThat(calls("stage")).containsExactly("$release/repository --update-snapshots -Drevision=2027.01.1")
  }

  @Test
  fun `a failed build is a failure, and a version of another form is not built`() {
    assertRefused(run("stage", "2027.1.1", "$release"), "named YYYY.MM.N")
    assertThat(calls("stage")).isEmpty()

    program(adapter.resolve("bin/stage-artifacts.sh"), "exit 1")
    assertThat(run("stage", "2027.01.1", "$release").status).isEqualTo(1)
  }

  // the bundle

  @Test
  fun `the rehearsal signs every staged file with a throw-away key, finds them unchanged, and keeps no bundle`() {
    staged()

    val run = run("rehearse", "$release")

    assertThat(run.status).describedAs(run.output).isEqualTo(0)
    assertThat(run.output).endsWith("The bundle has the ${publishedFiles().size} staged files unchanged, each signed and with its checksums.\n")
    // Signed with a throw-away key, it must not be handed on with the release.
    assertThat(release.resolve("bundle.zip")).doesNotExist()
  }

  @ParameterizedTest
  @CsvSource(
    delimiter = '|',
    value = [
      "DROPPED|.jar.asc|missing:    $CLIENT/$CLIENT-2027.01.1.jar.asc",
      "CHANGED|.jar|The bundle changed $CLIENT/$CLIENT-2027.01.1.jar.",
      "CHANGED|.jar.asc|The signature of $CLIENT/$CLIENT-2027.01.1.jar in the bundle does not fit",
      "CHANGED|.jar.md5|A checksum of $CLIENT/$CLIENT-2027.01.1.jar in the bundle does not fit",
      "CHANGED|.jar.sha1|A checksum of $CLIENT/$CLIENT-2027.01.1.jar in the bundle does not fit",
    ],
  )
  fun `a bundle that lacks a file, or in which something does not fit, is refused`(damage: String, file: String, expected: String) {
    staged()
    program(standIns.resolve("gpg"), QUICK_GPG)

    assertRefused(run("rehearse", "$release", damage to "$CLIENT-2027.01.1$file"), expected)
  }

  @Test
  fun `a staged release that lost a file, or has one more, is not bundled`() {
    staged()
    file("$CLIENT/$CLIENT-2027.01.1.jar").deleteExisting()
    file("$CLIENT/$CLIENT-2027.01.1-tests.jar").writeText("")

    assertRefused(run("bundle", "$release", "MAVEN_GPG_PRIVATE_KEY" to "x", "MAVEN_GPG_PASSPHRASE" to "y"),
      "missing:    $CLIENT/$CLIENT-2027.01.1.jar", "unexpected: $CLIENT/$CLIENT-2027.01.1-tests.jar")
    assertThat(release.resolve("bundle.zip")).doesNotExist()
  }

  @Test
  fun `without a key, with something that is none, or without a staged release, nothing is bundled`() {
    assertRefused(run("bundle", "$release"), "has no staged release")
    staged()

    assertRefused(run("bundle", "$release", "MAVEN_GPG_PASSPHRASE" to "x"), "These variables are empty: MAVEN_GPG_PRIVATE_KEY.")
    assertRefused(run("bundle", "$release", "MAVEN_GPG_PASSPHRASE" to "x", "MAVEN_GPG_PRIVATE_KEY" to "no key"), "MAVEN_GPG_PRIVATE_KEY is no key gpg can import")
    assertThat(release.resolve("bundle.zip")).doesNotExist()
  }

  @Test
  fun `a wrong passphrase is refused, and no key is left behind`() {
    staged()
    // Short, because gpg listens on a socket in it, and the path of one may have 107 characters only.
    val work = Files.createTempDirectory("keys")
    try {
      assertThat(run("rehearse", "$release", "TMPDIR" to "$work").status).isEqualTo(0)
      assertThat(work.listDirectoryEntries()).isEmpty()

      assertRefused(run("bundle", "$release", "TMPDIR" to "$work", "MAVEN_GPG_PRIVATE_KEY" to newKey("right"), "MAVEN_GPG_PASSPHRASE" to "wrong"), "has to be the passphrase of the key")
      assertThat(work.listDirectoryEntries()).isEmpty()
    } finally {
      work.toFile().deleteRecursively()
    }
  }

  // the upload

  @Test
  fun `the upload waits until Maven Central has published the bundle`() {
    bundled()

    val run = upload("STATES" to "PENDING VALIDATING none PUBLISHING PUBLISHED")

    assertThat(run.status).describedAs(run.output).isEqualTo(0)
    assertThat(run.output).endsWith("Maven Central published 2027.01.1.\n")
    assertThat(calls("curl")).hasSize(7)
      .first().asString().endsWith("$PORTAL/published?namespace=org.pbinitiative.zenbpm&name=process-engine-adapter-zenbpm-bom&version=2027.01.1")
    assertThat(calls("curl")[1])
      .endsWith("--form bundle=@$release/bundle.zip;type=application/octet-stream $PORTAL/upload?name=process-engine-adapters-zenbpm-2027.01.1&publishingType=AUTOMATIC")
    assertThat(calls("curl").last()).endsWith("--request POST $PORTAL/status?id=$DEPLOYMENT")
  }

  /** Every process of a machine can read the arguments of another one. */
  @Test
  fun `the token is an argument of no process and in no log`() {
    bundled()

    val run = upload("STATES" to "PUBLISHED")

    assertThat(standIns.resolve("curl.config").readText()).isEqualTo("header = \"Authorization: Bearer c29tZWJvZHk6YS1zZWNyZXQ=\"\n")
    assertThat(calls("curl").joinToString() + run.output).doesNotContain("c29tZWJvZHk6YS1zZWNyZXQ=", "a-secret")
  }

  @Test
  fun `a version Maven Central has already is not uploaded again, so that the job can be run again`() {
    bundled()

    assertThat(upload("HELD" to "{\"published\":true} 200")).isEqualTo(Run(0, "Maven Central has 2027.01.1 already. Nothing was uploaded.\n"))
    assertThat(calls("curl")).hasSize(1)
  }

  @ParameterizedTest
  @ValueSource(strings = ["error 500", "{} 200", "lost"])
  fun `where Maven Central does not say whether it has the version, nothing is uploaded`(answer: String) {
    bundled()

    assertFailed(upload("HELD" to answer), 1, "did not say whether it has 2027.01.1 already, so nothing was uploaded")
    assertThat(calls("curl")).hasSize(1)
  }

  @ParameterizedTest
  @CsvSource(
    delimiter = '|',
    value = [
      "HELD|Invalid 401|1|are no user token that may publish",
      "UPLOADED|lost|1|may have taken it all the same. Look at https://central.sonatype.com/publishing/deployments",
      "UPLOADED|gateway 502|1|may have taken it all the same",
      "UPLOADED|Bad bundle 400|3|did not take the upload of 2027.01.1: Bad bundle",
      "UPLOADED|maintenance 200|1|with no deployment id but: maintenance",
      "STATES|VALIDATING FAILED|3|refused the deployment $DEPLOYMENT and published nothing of it: {\"deploymentState\":\"FAILED\",\"errors\":{\"a\":[\"Javadocs must be provided\"]}}",
      "STATES|401 PUBLISHED|3|refuses the token now, so nobody here sees how the deployment $DEPLOYMENT ends",
    ],
  )
  fun `an upload that failed says why, and what to do`(answer: String, value: String, status: Int, expected: String) {
    bundled()

    assertFailed(upload(answer to value), status, expected)
  }

  @Test
  fun `another refused look at the deployment is made again, and the wait has an end`() {
    bundled()

    assertThat(upload("STATES" to "404 429 PUBLISHED").status).isEqualTo(0)
    assertFailed(upload("STATES" to "PUBLISHING", "CENTRAL_PATIENCE" to "1"), 1, "The deployment $DEPLOYMENT of 2027.01.1 is still 'PUBLISHING'.")
  }

  @Test
  fun `without a staged release, a bundle or a token nothing is uploaded`() {
    assertRefused(upload(), "has no staged release")
    staged()
    assertRefused(upload(), "has no bundle.zip")
    assertRefused(run("upload", "$release", "MAVEN_CENTRAL_USERNAME" to "somebody"), "These variables are empty: MAVEN_CENTRAL_TOKEN.")
    assertThat(calls("curl")).isEmpty()
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "publish", "stage 2027.01.1", "engine x", "documents", "refusals", "refusals 2027.01.1 documents"])
  fun `a command nobody knows, or without what it needs, does nothing`(command: String) {
    val run = run(*command.split(" ").filter { it.isNotEmpty() }.toTypedArray())

    assertThat(run.status).isEqualTo(2)
    assertThat(run.output).contains("bin/release.sh stage <version> <dir>", "bin/release.sh upload <dir>").doesNotContain("set -euo")
  }

  private fun assertRefused(run: Run, vararg expected: String) = assertFailed(run, 3, *expected)

  private fun assertFailed(run: Run, status: Int, vararg expected: String) {
    assertThat(run.status).describedAs(run.output).isEqualTo(status)
    assertThat(run.output).contains(*expected)
  }

  private fun publishedFiles(): List<String> {
    val process = ProcessBuilder("${adapter.resolve("bin/published-artifacts.sh")}", "2027.01.1").start()
    return process.inputStream.bufferedReader().readLines()
  }

  private fun file(name: String) = release.resolve("repository/org/pbinitiative/zenbpm/${name.substringBefore("/")}/2027.01.1/${name.substringAfter("/")}")

  /** Two files, because gpg takes a second or two for each. */
  private fun staged() {
    program(adapter.resolve("bin/published-artifacts.sh"), "printf '%s\\n' process-engine-adapter-zenbpm-bom/process-engine-adapter-zenbpm-bom-$1.pom $CLIENT/$CLIENT-$1.jar")
    publishedFiles().forEach {
      file(it).createParentDirectories().writeText("the content of $it")
      file("$it.sha1").writeText("a checksum")
      file(it).parent.resolveSibling("maven-metadata.xml").writeText("<metadata/>")
    }
  }

  /** The upload does not look into the bundle. */
  private fun bundled() {
    staged()
    release.resolve("bundle.zip").writeText("a bundle")
  }

  private fun upload(vararg environment: Pair<String, String>) =
    run("upload", "$release", "MAVEN_CENTRAL_USERNAME" to "somebody", "MAVEN_CENTRAL_TOKEN" to "a-secret", "CENTRAL_PAUSE" to "0", *environment)

  private fun newKey(passphrase: String): String {
    val home = Files.createTempDirectory("key")
    try {
      val gpg = "gpg --homedir $home --batch --quiet --pinentry-mode loopback --passphrase $passphrase"
      val process = ProcessBuilder("bash", "-c", "$gpg --quick-generate-key 'A key of a test' default default 1d 2>/dev/null && $gpg --armor --export-secret-keys; gpgconf --homedir $home --kill all").start()
      return process.inputStream.bufferedReader().readText().also { assertThat(it).contains("PRIVATE KEY") }
    } finally {
      home.toFile().deleteRecursively()
    }
  }

  private fun snapshotsLeadTo(version: String) = replace("pom.xml", Regex("<revision>.*</revision>"), "<revision>$version-SNAPSHOT</revision>")

  private fun theQuickstartNames(version: String) =
    replace("examples/quickstart/pom.xml", Regex("<zenbpm-adapter.version>.*</zenbpm-adapter.version>"), "<zenbpm-adapter.version>$version</zenbpm-adapter.version>")

  private fun pin(version: String, commit: String, image: String) = mapOf("version" to version, "commit" to commit, "image" to image).forEach { (name, value) ->
    replace("pom.xml", Regex("<zenbpm.$name>.*</zenbpm.$name>"), "<zenbpm.$name>$value</zenbpm.$name>")
  }

  private fun pinned(name: String) = Regex("<zenbpm.$name>(.*)</zenbpm.$name>").find(adapter.resolve("pom.xml").readText())!!.groupValues[1]

  private fun replace(file: String, old: Regex, new: String) {
    val text = adapter.resolve(file).readText()
    assertThat(old.findAll(text).count()).describedAs("$old in $file").isEqualTo(1)
    adapter.resolve(file).writeText(text.replace(old, Regex.escapeReplacement(new)))
  }

  /** Arguments of the script, and pairs for its environment. */
  private fun run(vararg arguments: Any): Run {
    val output = Files.createTempFile(directory, "output", ".txt")
    val process = ProcessBuilder(listOf("bash", "${adapter.resolve("bin/release.sh")}") + arguments.filterIsInstance<String>()).redirectErrorStream(true).redirectOutput(output.toFile())
    process.environment().run {
      keys.removeIf { it.startsWith("MAVEN_") || it.startsWith("GITHUB_") || it.startsWith("GH_") }
      putAll(mapOf("PATH" to "$standIns:${System.getenv("PATH")}", "STAND_INS" to "$standIns", "DIGEST" to RELEASED_IMAGE.substringAfter("@")))
      arguments.filterIsInstance<Pair<*, *>>().forEach { (name, value) -> put("$name", "$value") }
    }
    val started = process.start()
    check(started.waitFor(1, TimeUnit.MINUTES)) { started.destroyForcibly(); "The script did not end: ${output.readText()}" }
    return Run(started.exitValue(), output.readText())
  }

  private data class Run(val status: Int, val output: String)

  /** What a stand-in was called with. */
  private fun calls(program: String): List<String> = standIns.resolve("$program.calls").let { if (it.exists()) it.readLines() else emptyList() }

  private fun program(file: Path, script: String) {
    file.parent.createDirectories()
    file.writeText("#!/usr/bin/env bash\n$script\n")
    file.toFile().setExecutable(true)
  }

  private companion object {
    const val REPOSITORY = "pbinitiative/process-engine-adapters-zenbpm"
    const val CLIENT = "process-engine-adapter-zenbpm-client"
    const val PORTAL = "https://central.sonatype.com/api/v1/publisher"
    const val COMMIT = "653615d8d1a8b81ca33eebc3e3a433b272bb8ffc"
    const val RELEASED_COMMIT = "9b8a0f02b02915b47f707b5b380e2a66a4a10e9e"
    const val RELEASED_IMAGE = "ghcr.io/pbinitiative/zenbpm@sha256:295ca2a270b747615aff5f7fee193224df418f8a7aa55e606cd47ee152c23157"
    const val DEPLOYMENT = "28570f16-da32-4c14-bd2e-c1acc0782365"

    /** Signs with the checksum of the file. It is there for the tests in which something else than the key is wrong, because gpg needs seconds for each. */
    val QUICK_GPG = """
      case " $* " in
        *" --detach-sign "*) while [ "$1" != --output ]; do shift; done; sha256sum <"$3" >"$2" ;;
        *" --verify "*) while [ "$1" != --verify ]; do shift; done; sha256sum <"$3" | cmp --silent - "$2" ;;
        *) echo 'a key' ;;
      esac
    """.trimIndent()

    /** Each notes its call and answers what the test put into the environment. One that is asked for anything else fails. */
    val STAND_INS = mapOf(
      "git" to """
        echo "$*" >>"${'$'}STAND_INS/git.calls"
        [ -z "${'$'}{GIT_FAILS:-}" ] || exit 128
        case "$*" in
          ls-remote*) [ -z "${'$'}{LS_REMOTE:-}" ] || printf '%s\n' "${'$'}LS_REMOTE" ;;
          *" rev-parse HEAD") echo $COMMIT ;;
          *) exit 3 ;;
        esac
      """.trimIndent(),
      "gh" to """
        echo "$1 $2" >>"${'$'}STAND_INS/gh.calls"
        if [ -n "${'$'}{GH_FAILS:-}" ]; then echo "${'$'}GH_FAILS" >&2; exit 1; fi
        if [ -n "${'$'}{GH_FAILS_FOR:-}" ] && [[ "$2" == *"${'$'}GH_FAILS_FOR"* ]]; then echo 'HTTP 500' >&2; exit 1; fi
        missing() { echo 'gh: Not Found (HTTP 404)' >&2; exit 1; }
        case "$2" in
          */git/ref/tags/*) [ -n "${'$'}{TAG_OBJECT:-}" ] || missing; echo "${'$'}TAG_OBJECT" ;;
          */git/tags/*) printf '%s\n' "${'$'}TAG_MESSAGE" ;;
          */compare/*) [ -n "${'$'}{COMPARED:-}" ] || missing; echo "${'$'}COMPARED" ;;
          */deployment-branch-policies*)
            open_to="${'$'}{OPEN_TO:-tag 20*}"
            hidden=0
            if [[ "${'$'}open_to" == *" and more" ]]; then open_to="${'$'}{open_to% and more}"; hidden=1; fi
            jq -n --arg open_to "${'$'}open_to" --argjson hidden "${'$'}hidden" '
              (${'$'}open_to | if . == "none" then [] else split(", ") | map(split(" ") | {type: .[0], name: .[1]}) end) as ${'$'}policies |
              {total_count: ((${'$'}policies | length) + ${'$'}hidden), branch_policies: ${'$'}policies}' | jq -r "$4" ;;
          */environments/*)
            [ -n "${'$'}{ENVIRONMENT:-}" ] || missing
            read -r reviewers bypass restricted <<<"${'$'}ENVIRONMENT"
            jq -n --argjson reviewers "${'$'}reviewers" --argjson bypass "${'$'}bypass" --argjson restricted "${'$'}restricted" '
              {can_admins_bypass: ${'$'}bypass,
               protection_rules: [{type: "branch_policy"}, (if ${'$'}reviewers > 0 then {type: "required_reviewers", reviewers: [range(${'$'}reviewers) | {type: "User"}]} else empty end)],
               deployment_branch_policy: (if ${'$'}restricted then {protected_branches: false, custom_branch_policies: true} else null end)}' | jq -r "$4" ;;
          *) exit 3 ;;
        esac
      """.trimIndent(),
      "curl" to """
        echo "$*" >>"${'$'}STAND_INS/curl.calls"
        previous=""
        for argument in "$@"; do
          [ "${'$'}previous" != --config ] || cat "${'$'}argument" >"${'$'}STAND_INS/curl.config"
          previous="${'$'}argument"
        done
        answer() { [ "$1" != lost ] || exit 28; printf '%s\n%s' "${'$'}{1% *}" "${'$'}{1##* }"; }
        case " $* " in
          *" $PORTAL/published"*) held='{"published":false} 200'; answer "${'$'}{HELD:-${'$'}held}" ;;
          *" $PORTAL/upload"*) answer "${'$'}{UPLOADED:-$DEPLOYMENT 201}" ;;
          *" $PORTAL/status"*)
            read -ra states <<<"${'$'}STATES"
            look="$(sed -n 'H; /\/upload/h; ${'$'}{x; p}' "${'$'}STAND_INS/curl.calls" | grep -c /status)"
            state="${'$'}{states[look - 1]:-${'$'}{states[-1]}}"
            [ "${'$'}state" != none ] || exit 28
            [[ ! "${'$'}state" =~ ^4[0-9][0-9]$ ]] || { answer "refused ${'$'}state"; exit 0; }
            errors=""
            [ "${'$'}state" != FAILED ] || errors=',"errors":{"a":["Javadocs must be provided"]}'
            printf '{"deploymentState":"%s"%s}\n200' "${'$'}state" "${'$'}errors" ;;
          *" --head "*)
            [ -n "${'$'}DIGEST" ] || exit 22
            printf 'HTTP/2 200\r\ndocker-content-digest: %s\r\n\r\n' "${'$'}DIGEST" ;;
          *" https://ghcr.io/token"*) echo '{"token":"a-token"}' ;;
          *) exit 3 ;;
        esac
      """.trimIndent(),
      // Packs as the real one does, behind a damage a test asks for.
      "zip" to """
        if [ -n "${'$'}{DROPPED:-}" ]; then find . -name "${'$'}DROPPED" -delete; fi
        if [ -n "${'$'}{CHANGED:-}" ]; then
          while read -r file; do
            case "${'$'}file" in
              *.asc) cp "$(find . -name '*.pom.asc')" "${'$'}file" ;;
              *) echo 0 >"${'$'}file" ;;
            esac
          done < <(find . -name "${'$'}CHANGED")
        fi
        PATH="${'$'}{PATH#"${'$'}STAND_INS:"}" exec zip "$@"
      """.trimIndent(),
    )
  }
}
