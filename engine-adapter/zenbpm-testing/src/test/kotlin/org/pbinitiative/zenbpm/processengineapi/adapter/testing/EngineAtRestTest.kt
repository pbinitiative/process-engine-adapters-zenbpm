/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** What the engine shows for a few milliseconds only. */
@Timeout(60)
internal class EngineAtRestTest {

  private val looks = AtomicInteger()

  @Test
  fun `an instance rests when none of its tokens runs, and one without children is looked at once`() {
    engine(instance = { if (it < 3) row(1, token("TokenStateWaiting"), token("TokenStateRunning")) else row(1, token("TokenStateWaiting"), token("TokenStateFailed")) }) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(3)
    }
  }

  @Test
  fun `an instance rests when the processes it called do, however deep, and a second look finds the same`() {
    // The called one has ended and the calling one does not know it yet, as a look may find them that comes between.
    val calling = { look: Int -> row(1, token("TokenStateWaiting", if (look < 3) 11 else 12)) }
    val called = { look: Int -> if (look < 2) row(2, token("TokenStateRunning"), parent = 1) else row(2, state = "completed", parent = 1) }
    engine(instance = calling, children = { listOf(called(it)) }, child = called) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(4)
    }
  }

  @Test
  fun `an instance that a node does not know yet, and an engine that does not answer, are asked again`() {
    engine(instance = { if (it < 3) null else row(1, token("TokenStateWaiting")) }) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(3)
    }
    looks.set(0)
    val engine = FakeEngine { if (looks.incrementAndGet() < 3) it.answer(503) else it.answer(200, row(1, state = "completed")) }
    engine.rest { rest, _ -> rest.await { listOf(1) } }
    assertThat(looks).hasValue(3)
  }

  @Test
  fun `an instance that never rests is waited for until the time is over, and that is a warning and no failure`() {
    engine(instance = { row(1, token("TokenStateRunning")) }, timeout = Duration.ofMillis(200)) { rest, _ ->
      val begun = System.nanoTime()

      val log = logged { rest.await { listOf(1) } }

      assertThat(Duration.ofNanos(System.nanoTime() - begun)).isGreaterThanOrEqualTo(Duration.ofMillis(200))
      assertThat(log).contains("PROCESS-ENGINE-ZENBPM-503", "PT0.2S are over")
    }
  }

  @Test
  fun `an answer that no repetition changes ends the wait at once`() {
    FakeEngine { it.answer(500).also { looks.incrementAndGet() } }.rest { rest, _ ->
      assertThat(logged { rest.await { listOf(1) } }).contains("PROCESS-ENGINE-ZENBPM-503")

      assertThat(looks).hasValue(1)
    }
  }

  @Test
  fun `a thread that is interrupted waits no longer, and stays interrupted`() {
    engine(instance = { row(1, token("TokenStateRunning")) }) { rest, _ ->
      Thread.currentThread().interrupt()

      rest.await { listOf(1) }

      assertThat(Thread.interrupted()).isTrue()
    }
  }

  @Test
  fun `around a task it is the instance at the top that has to rest`() {
    engine(
      instance = { row(1, token(if (it < 3) "TokenStateRunning" else "TokenStateWaiting")) }, children = { listOf(row(2, state = "completed", parent = 1)) }, child = { row(2, state = "completed", parent = 1) },
    ) { rest, engine ->
      rest.awaitAround("7")

      assertThat(engine.requests.map { it.first }).startsWith("/v1/jobs/7", "/v1/process-instances/2", "/v1/process-instances/1")
      assertThat(looks.get()).isGreaterThanOrEqualTo(4)
    }
  }

  /** Instance 1, which may have called instance 2, each as the number of the look says. A look begins with instance 1. */
  private fun engine(instance: (Int) -> String?, children: (Int) -> List<String> = { emptyList() }, child: (Int) -> String = { "" }, timeout: Duration = Duration.ofSeconds(30), test: (EngineAtRest, FakeEngine) -> Unit) =
    FakeEngine {
      when (it.requestURI.path) {
        "/v1/process-instances/1" -> instance(looks.incrementAndGet())?.let { row -> it.answer(200, row) } ?: it.answer(404)
        "/v1/process-instances/2" -> it.answer(200, child(looks.get()))
        "/v1/jobs/7" -> it.answer(200, """{"key": 7, "type": "t", "state": "completed", "elementId": "task", "elementType": "SERVICE_TASK", "elementInstanceKey": 9, "processInstanceKey": 2, "createdAt": "2026-12-30T15:14:12Z", "inputVariables": {}}""")
        else -> children(looks.get()).takeIf { _ -> "parentProcessInstanceKey=1" in it.requestURI.query }.orEmpty()
          .let { rows -> it.answer(200, """{"partitions": [{"partition": 1, "items": [${rows.joinToString()}], "totalCount": ${rows.size}}], "count": ${rows.size}, "page": 1, "size": 100, "totalCount": ${rows.size}}""") }
      }
    }.rest(timeout) { rest, engine -> test(rest, engine) }

  private fun FakeEngine.rest(timeout: Duration = Duration.ofSeconds(30), test: (EngineAtRest, FakeEngine) -> Unit) = use {
    ZenBpmRestClient(ZenBpmClientConfiguration(address, "localhost:1", "rest")).use { client ->
      test(EngineAtRest(InstanceReader(EngineCommands(client, ZenBpmCommandRetry(), Runnable::run).calls), timeout), this)
    }
  }

  private fun token(state: String, element: Int = 11) = """{"elementInstanceKey": $element, "elementId": "e", "state": "$state", "createdAt": "2026-12-30T15:14:12Z"}"""

  private fun row(key: Int, vararg tokens: String, state: String = "active", parent: Int? = null) =
    """{"key": $key, "processDefinitionKey": 2, "version": 1, "createdAt": "2026-12-30T15:14:12.78Z", "state": "$state", "processType": "${if (parent == null) "default" else "callActivity"}",
      ${parent?.let { "\"parentProcessInstanceKey\": $it," }.orEmpty()} "variables": {}, "activeElementInstances": [${tokens.joinToString()}]}"""
}
