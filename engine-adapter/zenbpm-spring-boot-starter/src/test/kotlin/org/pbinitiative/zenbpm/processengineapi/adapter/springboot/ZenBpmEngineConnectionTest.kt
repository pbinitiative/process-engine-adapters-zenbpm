/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException

@ExtendWith(OutputCaptureExtension::class)
class ZenBpmEngineConnectionTest {

  private fun ZenBpmEngineConnection.ask(): CompletableFuture<*> = commands.execute(StartProcessByDefinitionCmd("p"), {}) { call { ready() } }

  @Test
  fun `the end waits for the answer to a command, and takes no further one`(output: CapturedOutput) {
    LocalEngine(held = true).use { engine ->
      ZenBpmRestClient(ZenBpmClientConfiguration(engine.address, "localhost:1", "me")).use { client ->
        val connection = ZenBpmEngineConnection(client, Duration.ofSeconds(30))
        val command = connection.ask()
        engine.awaitRequest()
        engine.answerIn(Duration.ofSeconds(1))

        connection.close()

        assertThat(command).isCompleted()
        assertThat(connection.ask().failure()).isInstanceOf(RejectedExecutionException::class.java)
        assertThat(output.all).doesNotContain("PROCESS-ENGINE-ZENBPM-401")
      }
    }
  }

  @Test
  fun `a command that goes on for long is given up, and its future fails before the client goes`(output: CapturedOutput) {
    LocalEngine(held = true).use { engine ->
      ZenBpmRestClient(ZenBpmClientConfiguration(engine.address, "localhost:1", "me")).use { client ->
        val connection = ZenBpmEngineConnection(client, Duration.ofSeconds(30), patience = Duration.ofMillis(200))
        val command = connection.ask()
        engine.awaitRequest()
        val before = System.nanoTime()

        connection.close()

        assertThat(command).isCompletedExceptionally()
        assertThat(Duration.ofNanos(System.nanoTime() - before)).isLessThan(Duration.ofSeconds(10))
        assertThat(output.all).containsOnlyOnce("PROCESS-ENGINE-ZENBPM-401")
        connection.close()
        assertThat(output.all).containsOnlyOnce("PROCESS-ENGINE-ZENBPM-401")
      }
    }
  }
}
