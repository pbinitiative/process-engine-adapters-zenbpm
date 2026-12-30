/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.boot.health.contributor.Status
import org.springframework.boot.health.registry.HealthContributorRegistry
import org.springframework.context.ApplicationContext
import kotlin.concurrent.thread

/** What the application says of its engine while the engine comes and goes. */
internal class ZenBpmHealthIT {

  /** As `/actuator/health` asks for it, under the name an application sees. */
  private fun ApplicationContext.health(): Health = checkNotNull((getBean(HealthContributorRegistry::class.java).getContributor("zenbpm") as HealthIndicator).health(true))

  @Test
  fun `it is down while the engine is stopped, and up again when it is back`() {
    ZenBpmEngineContainer().use { container ->
      container.start()
      TcpRelay.to(container.restAddress.removePrefix("http://")).use { rest ->
        ApplicationOfTheTest.start("engine.rest-address=http://${rest.address}", "engine.request-timeout=2s", "service-tasks.delivery-strategy=CUSTOM", engine = container).use {
          assertThat(it.health().status).isEqualTo(Status.UP)

          val restarting = thread { container.restart() }
          eventually { it.health().status == Status.DOWN }
          restarting.join()
          rest.cut()
          rest.restoreTo(container.restAddress.removePrefix("http://"))

          eventually { it.health().status == Status.UP }
        }
      }
    }
  }

  @Test
  fun `it stays up without the job stream, and says that the stream is down`() {
    TcpRelay.to(ZenBpmEngineContainer.shared().grpcAddress).use { grpc ->
      ApplicationOfTheTest.start("engine.grpc-address=${grpc.address}").use {
        eventually { it.health().details["jobStream"] == "connected" }
        assertThat(it.health().details["lifecycle"]).isEqualTo("RUNNING")

        grpc.cut()

        eventually { "${it.health().details["jobStream"]}".startsWith("down since ") }
        assertThat(it.health().status).isEqualTo(Status.UP)
      }
    }
  }

  /** What Spring does with a test context that is not in use. The lifecycle does not come back, and somebody who looks for the reason finds it here. */
  @Test
  fun `a context that was paused says that nothing is delivered any more`() {
    ApplicationOfTheTest.start().use {
      it.pause()
      it.restart()

      val health = it.health()

      assertThat(health.status).isEqualTo(Status.UP)
      assertThat(health.details).containsEntry("lifecycle", "STOPPED").containsEntry("jobStream", "closed")
    }
  }
}
