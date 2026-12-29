/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.IOException

internal class EngineRestartIT {

  @Test
  fun `a restarted engine still has its instances, jobs and test mode, and a relay reaches it at the old address`() {
    ZenBpmEngineContainer().use { engine ->
      engine.start()
      TcpRelay.to(engine.restAddress.removePrefix("http://")).use { relay ->
        val throughRelay = EngineRequests("http://${relay.address}")
        val model = checkNotNull(javaClass.getResource("$PROCESS.bpmn")).readText()
        assertThat(throughRelay.post("/v1/process-definitions", "application/octet-stream", model).statusCode()).isEqualTo(201)
        assertThat(throughRelay.post("/v1/process-instances", "application/json", """{"bpmnProcessId":"$PROCESS"}""").statusCode()).isEqualTo(201)
        val job = activeJob(throughRelay)
        val container = engine.containerId

        relay.cut()
        assertThatThrownBy { throughRelay.get("/system/health/ready") }.isInstanceOf(IOException::class.java)
        engine.restart()
        relay.restoreTo(engine.restAddress.removePrefix("http://"))

        assertThat(engine.containerId).isEqualTo(container)
        assertThat(activeJob(throughRelay)).isEqualTo(job)
        // Here and not on the shared engine, because the call moves the timers of every test.
        val advanced = throughRelay.post("/system/v1/timers/advance", "application/json", """{"duration":"PT1S"}""")
        assertThat(advanced.statusCode()).describedAs("the engine is in test mode: %s", advanced.body()).isEqualTo(200)
      }
      engine.stop()
      assertThat(engine.containerInfo).describedAs("nothing of a stopped engine is remembered").isNull()
    }
  }

  @Test
  fun `an engine that does not run cannot be restarted`() {
    assertThatThrownBy { ZenBpmEngineContainer().restart() }.hasMessageContaining("running engine")
  }

  private fun activeJob(requests: EngineRequests): String {
    val jobs = requests.get("/v1/jobs?jobType=$PROCESS&state=active").body()
    return checkNotNull(Regex(""""key"\s*:\s*(\d+)""").findAll(jobs).map { it.groupValues[1] }.singleOrNull()) { "not one active job in $jobs" }
  }

  private companion object {
    const val PROCESS = "waits-at-a-service-task"
  }
}
