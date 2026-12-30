/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration

internal class ZenBpmEngineWaitIT {

  @Test
  fun `the engine the tests run against is the one the adapter calls tested`() {
    val engine = ZenBpmEngineContainer.shared()
    ZenBpmRestClient(ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, "engine-wait-it")).use { client ->
      val log = logged { ZenBpmEngineWait(client, engine.restAddress).awaitReady(Duration.ofMinutes(1)) }

      assertThat(log).contains("PROCESS-ENGINE-ZENBPM-014", client.status().commit).doesNotContain("PROCESS-ENGINE-ZENBPM-015")
    }
  }
}
