/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeout
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ConcurrentSubscriptionRepository
import org.pbinitiative.zenbpm.processengineapi.adapter.task.JobEnricher
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenUserTasks
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSnapshots
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** A change of the payload at a node that lags behind. The engine of the tests has one node, which never does. */
internal class ZenBpmPayloadApiTest {

  @Test
  fun `a change returns when it can be read, and not before`() {
    val reads = AtomicInteger()
    val engine = FakeEngine { if (it.requestMethod == "PATCH") it.answer(204) else it.answer(200, instance(if (reads.incrementAndGet() < 3) """{"amount": 1}""" else """{"amount": 2.0}""")) }

    engine.payloads { it.updateProcessPayload("1", mapOf("amount" to 2)) }

    assertThat(reads).hasValue(3)
  }

  @Test
  fun `a change that never can be read fails, and says which variable it is`() {
    val stale = FakeEngine { if (it.requestMethod == "PATCH") it.answer(204) else it.answer(200, instance("""{"amount": 1, "name": "a"}""")) }

    stale.payloads { payloads ->
      assertTimeout(Duration.ofSeconds(10)) {
        assertThatThrownBy { payloads.updateProcessPayload("1", mapOf("amount" to 2, "name" to "a", "nothing" to null)) }.isInstanceOf(IllegalStateException::class.java)
          .hasMessage("The process instance 1 does not show what was set of its payload within PT2S: [amount, nothing].")
      }
    }
  }

  @Test
  fun `an instance that is not known yet is asked for again, and one that never is fails with the answer of the engine`() {
    val changes = AtomicInteger()
    val late = FakeEngine {
      when {
        it.requestMethod == "GET" -> it.answer(200, instance("""{"amount": 2}"""))
        changes.incrementAndGet() < 3 -> it.answer(404, """{"code": "NOT_FOUND", "message": "no such instance"}""")
        else -> it.answer(204)
      }
    }

    late.payloads { it.updateProcessPayload("1", mapOf("amount" to 2)) }

    assertThat(changes).hasValue(3)
    FakeEngine(404, """{"code": "NOT_FOUND", "message": "no such instance"}""").payloads { payloads ->
      assertThatThrownBy { payloads.updateProcessPayload("1", mapOf("amount" to 2)) }.isInstanceOf(ZenBpmException::class.java).hasMessageContaining("no such instance")
    }
  }

  private fun FakeEngine.payloads(test: (ZenBpmPayloadApi) -> Unit) = use {
    ZenBpmRestClient(ZenBpmClientConfiguration(address, "localhost:1", "payloads")).use { client ->
      val calls = EngineCommands(client, ZenBpmCommandRetry(), Runnable::run).calls
      test(ZenBpmPayloadApi(calls, TaskSnapshots(calls, JobEnricher(calls), OpenUserTasks(ConcurrentSubscriptionRepository()))))
    }
  }

  private fun instance(variables: String) =
    """{"key": 1, "processDefinitionKey": 2, "version": 1, "createdAt": "2026-12-30T15:14:12.78Z", "state": "active", "processType": "default", "variables": $variables, "activeElementInstances": []}"""
}
