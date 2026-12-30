/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.testcontainers.utility.DockerImageName
import java.time.Duration

internal class ZenBpmEngineContainerIT {

  private val engine = ZenBpmEngineContainer.shared()
  private val requests = EngineRequests(engine.restAddress)

  /**
   * Compares with the commit of the root POM that Failsafe hands in, and not with [ZenBpmEngineContainer.pinnedCommit]: a
   * resource filled in from the wrong property would agree with itself. The version the engine reports is that of the last
   * release and proves nothing, see decision 6 in the repository's DECISIONS.md.
   */
  @Test
  fun `the engine reports the pinned commit`() {
    val pinned = fromTheRootPom("zenbpm.commit")
    val status = requests.get("/system/status").body()

    val reported = Regex(""""commitId"\s*:\s*"([^"]*)"""").find(status)?.groupValues?.get(1)

    assertThat(reported).describedAs("git.commitId of %s", status).isEqualTo(pinned.take(12))
    assertThat(ZenBpmEngineContainer.pinnedCommit()).isEqualTo(pinned)
  }

  @Test
  fun `the container runs the pinned image`() {
    assertThat(engine.containerInfo?.config?.image).isEqualTo(DockerImageName.parse(fromTheRootPom("zenbpm.image")).asCanonicalNameString())
  }

  @Test
  fun `the engine is ready once it is started`() {
    assertThat(requests.get("/system/health/ready").statusCode()).isEqualTo(200)
  }

  @Test
  fun `every test of a JVM gets the same engine`() {
    assertThat(ZenBpmEngineContainer.shared()).isSameAs(engine)
    assertThat(ZenBpmEngineContainer.shared(DockerImageName.parse(fromTheRootPom("zenbpm.image")))).isSameAs(engine)
  }

  @Test
  fun `another image has a shared engine of its own, and one that does not start is not tried again`() {
    val missing = DockerImageName.parse("zenbpm:never-built-and-shared")

    val first = catchThrowable { ZenBpmEngineContainer.shared(missing) }

    assertThat(first).hasMessageContaining("zenbpm:never-built-and-shared")
    assertThat(catchThrowable { ZenBpmEngineContainer.shared(missing) }).isSameAs(first)
  }

  @Test
  fun `a missing local image is reported at once, with the script that builds it`() {
    val missing = ZenBpmEngineContainer(DockerImageName.parse("zenbpm:never-built"))

    assertTimeoutPreemptively(Duration.ofSeconds(20)) {
      assertThatThrownBy { missing.start() }.hasMessageContaining("zenbpm:never-built").hasMessageContaining("bin/build-engine-image.sh")
    }
  }

  @Test
  fun `an engine that ends while it starts is reported without waiting for the timeout`() {
    // Testcontainers reads the ports first, and an engine that has ended by then never gets to the wait for readiness.
    val ending = ZenBpmEngineContainer()
      .withEnv("CLUSTER_RAFT_BOOTSTRAP_EXPECT", "not a number")
      .withCreateContainerCmdModifier { it.withEntrypoint("sh", "-c", "sleep 3; exec ./zenbpm") }
      .withStartupAttempts(1)

    assertTimeoutPreemptively(Duration.ofSeconds(60)) {
      assertThatThrownBy { ending.start() }.hasStackTraceContaining("The engine ended before it was ready").hasStackTraceContaining("parsing field BootstrapExpect")
    }
  }

  private fun fromTheRootPom(property: String): String =
    checkNotNull(System.getProperty(property)) { "Failsafe hands in '$property'. Run this test through Maven." }
}
