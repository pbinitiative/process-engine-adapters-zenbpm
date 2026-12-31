/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * `bin/check-published.py` holds what a build would publish to what an application and Maven Central need. The real artifacts are checked by
 * `bin/run-quickstart.sh`, once they are built; these are made up in their form.
 */
internal class PublishedArtifactsTest {

  @TempDir
  lateinit var repository: Path

  @Test
  fun `the files of a snapshot are accepted, whose names have the time of the upload`() {
    publish(SNAPSHOT)

    assertThat(problems()).isEmpty()
  }

  @Test
  fun `the files of a release are accepted`() {
    publish(RELEASE)

    assertThat(problems()).isEmpty()
  }

  @Test
  fun `a file that is missing is reported`() {
    publish(RELEASE)
    file("core", RELEASE, "-sources.jar").deleteExisting()

    assertThat(problems()).containsExactly("missing: $PREFIX-core/$PREFIX-core-$RELEASE-sources.jar")
  }

  @Test
  fun `a file nobody meant to publish is reported`() {
    publish(RELEASE)
    file("adapter-testing", RELEASE, ".jar").createParentDirectories().writeText("")

    assertThat(problems()).containsExactly("not to be published: $PREFIX-adapter-testing/$PREFIX-adapter-testing-$RELEASE.jar")
  }

  @Test
  fun `artifacts of two versions and no artifact at all are reported`() {
    assertThat(problems()).singleElement().asString().contains("one version").contains("none")

    publish(RELEASE)
    publish(SNAPSHOT)

    assertThat(problems()).singleElement().asString().contains("one version").contains(RELEASE).contains(SNAPSHOT)
  }

  @ParameterizedTest
  @CsvSource(
    delimiter = '|',
    value = [
      "core|<licenses>|<parent><artifactId>root</artifactId></parent><licenses>|core: has a <parent>, which only this build can use",
      "core|<licenses>|<build/><licenses>|core: has a <build>, which only this build can use",
      "core|<licenses>|<repositories/><licenses>|core: has a <repositories>, which only this build can use",
      "core|<licenses>|<distributionManagement/><licenses>|core: has a <distributionManagement>, which only this build can use",
      "core|<name>a name</name>|''|core: has no <name>",
      "core|<url>a licence</url>|''|core: has no <licenses/license/url>",
      "core|<url>the sources</url>|<url/>|core: has no <scm/url>",
      "core|<artifactId>process-engine-adapter-zenbpm-core<|<artifactId>core<|core: does not name itself",
      "core|<licenses>|<dependencyManagement/><licenses>|core: manages versions, which only the BOM may do",
      "core|<version>1.8</version>|''|core: names process-engine-api without a version anybody can read: ''",
      "core|<version>1.8</version>|<version>\${api}</version>|core: names process-engine-api without a version anybody can read: '\${api}'",
      "core|<version>1.8</version>|<version>1.8</version><scope>test</scope>|core: names process-engine-api with the scope test",
      "core|zenbpm-client<|zenbpm-adapter-testing<|core: names process-engine-adapter-zenbpm-adapter-testing, which is not published",
      "core|client</artifactId><version>2027.01.1|client</artifactId><version>2027.01.2|core: names process-engine-adapter-zenbpm-client in the version 2027.01.2",
      "bom|zenbpm-client<|zenbpm-other<|bom: does not manage process-engine-adapter-zenbpm-client in the version 2027.01.1",
      "bom|<api>1.8</api>|<api>1.7</api>|bom: does not manage process-engine-api in the version 1.8",
      "bom|testing-jgiven<|testing-other<|bom: does not manage process-engine-api-testing-jgiven in the version 1",
      "bom|<dependencies>|<dependencies><dependency><groupId>org.junit</groupId><artifactId>junit-bom</artifactId><version>6.1.3</version></dependency>|bom: manages junit-bom, which is the application's to choose",
      "bom|<dependencies>|<dependencies><dependency><groupId>dev.bpm-crafters.process-engine-api</groupId><artifactId>process-engine-api-other</artifactId><version>1.8</version></dependency>|bom: manages process-engine-api-other, which no published artifact names",
      "bom|<version>1</version>|<version>2</version>|bom: does not manage process-engine-api-testing-jgiven in the version 1",
      "bom|<packaging>pom<|<packaging>jar<|bom: is no <packaging>pom</packaging>, so it would have to come with a jar",
      "bom|<version>1</version>|<version>1</version><scope>import</scope>|bom: names process-engine-api-testing-jgiven with the scope import",
      "bom|<version>1</version>|<version>1-SNAPSHOT</version>|bom: is a release and names the snapshot process-engine-api-testing-jgiven 1-SNAPSHOT",
    ],
  )
  fun `a POM that cannot be used without this build, or would be refused, is reported`(module: String, good: String, bad: String, problem: String) {
    publish(RELEASE)
    val pom = file(module, RELEASE, ".pom")
    assertThat(pom.readText()).contains(good)
    pom.writeText(pom.readText().replaceFirst(good, bad))

    assertThat(problems()).contains("$PREFIX-$problem")
  }

  /** What the check says is wrong, line by line. */
  private fun problems(): List<String> {
    val script = RepositoryFiles.ofThisBuild().root.resolve("bin/check-published.py")
    val process = ProcessBuilder("python3", "$script", "$repository").redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText().trim()
    return if (process.waitFor() == 0) emptyList() else output.lines()
  }

  private fun publish(version: String) {
    LIBRARIES.forEach { module ->
      file(module, version, ".jar").createParentDirectories().writeText("")
      file(module, version, "-sources.jar").writeText("")
      file(module, version, "-javadoc.jar").writeText("")
      file(module, version, ".pom").writeText(pom(module, version, dependenciesOf(module, version)))
    }
    val managed = LIBRARIES.joinToString("") { ours(it, "\${project.version}") } + api("process-engine-api", "\${api}") + forTests("jgiven") + forTests("core")
    file("bom", version, ".pom").createParentDirectories()
      .writeText(pom("bom", version, "<packaging>pom</packaging><properties><api>1.8</api></properties><dependencyManagement><dependencies>$managed</dependencies></dependencyManagement>"))
    // Maven adds these to every upload.
    file("bom", version, ".pom").let { it.copyTo(it.resolveSibling("${it.fileName}.sha1")) }
    file("bom", version, ".pom").resolveSibling("maven-metadata.xml").writeText("")
  }

  private fun dependenciesOf(module: String, version: String) =
    when (module) {
      "core" -> "<dependencies>${ours("client", version)}${api("process-engine-api", "1.8")}</dependencies>"
      "testing" -> "<dependencies>${forTests("core")}</dependencies>"
      else -> ""
    }

  private fun ours(module: String, version: String) =
    "<dependency><groupId>org.pbinitiative.zenbpm</groupId><artifactId>$PREFIX-$module</artifactId><version>$version</version></dependency>"

  private fun api(artifact: String, version: String) =
    "<dependency><groupId>dev.bpm-crafters.process-engine-api</groupId><artifactId>$artifact</artifactId><version>$version</version></dependency>"

  private fun forTests(artifact: String) =
    "<dependency><groupId>dev.bpm-crafters.process-engine-api-testing</groupId><artifactId>process-engine-api-testing-$artifact</artifactId><version>1</version></dependency>"

  private fun file(module: String, version: String, ending: String): Path =
    repository.resolve("org/pbinitiative/zenbpm/$PREFIX-$module/$version/$PREFIX-$module-${version.replace("SNAPSHOT", "20261231.042822-1")}$ending")

  private fun pom(module: String, version: String, rest: String) =
    "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><groupId>org.pbinitiative.zenbpm</groupId><artifactId>$PREFIX-$module</artifactId><version>$version</version>" +
      "<name>a name</name><description>text</description><url>a page</url>" +
      "<licenses><license><name>a licence</name><url>a licence</url></license></licenses><developers><developer><name>a person</name></developer></developers>" +
      "<scm><connection>c</connection><developerConnection>d</developerConnection><url>the sources</url></scm>$rest</project>"

  private companion object {
    const val PREFIX = "process-engine-adapter-zenbpm"
    const val RELEASE = "2027.01.1"
    const val SNAPSHOT = "2027.01.1-SNAPSHOT"
    val LIBRARIES = listOf("client", "core", "spring-boot-starter", "testing", "test-container")
  }
}
