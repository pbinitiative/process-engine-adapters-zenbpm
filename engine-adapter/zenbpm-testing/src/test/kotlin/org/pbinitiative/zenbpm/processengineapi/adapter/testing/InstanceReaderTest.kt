/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Instant

internal class InstanceReaderTest {

  /** The engine sorts by time alone, so it may answer in any order what happened in the same millisecond. No test can make it do so when it wants. */
  @Test
  fun `what happened in the same millisecond is in the order of its keys, across the rows`() {
    val histories = mapOf(
      // As text the first of these times would come last.
      "1" to listOf(entry(2, "to-sub", ".78Z"), entry(1, "start", ".78Z"), entry(3, "sub", ".781Z"), entry(9, "end", ".79Z"), entry(8, "to-end", ".79Z")),
      "2" to listOf(entry(5, "to-sub-end", ".781Z"), entry(4, "sub-start", ".781Z"), entry(6, "sub-end", ".79Z")),
    )
    val engine = FakeEngine {
      val items = histories.getValue(it.requestURI.path.substringBeforeLast("/history").substringAfterLast("/"))
      val answer = """{"items": [${items.joinToString()}], "count": ${items.size}, "page": 1, "size": 1000, "totalCount": ${items.size}}""".encodeToByteArray()
      it.sendResponseHeaders(200, answer.size.toLong())
      it.responseBody.write(answer)
    }
    engine.use {
      ZenBpmRestClient(ZenBpmClientConfiguration(engine.address, "localhost:1", "history")).use { client ->
        val reader = InstanceReader(EngineCommands(client, ZenBpmCommandRetry(), Runnable::run).calls, repeats = false)

        val path = reader.historyOf(listOf(row(1, ProcessType.DEFAULT), row(2, ProcessType.SUBPROCESS))).map { it.elementId }

        assertThat(path).containsExactly("start", "to-sub", "sub", "sub-start", "to-sub-end", "sub-end", "to-end", "end")
      }
    }
  }

  private fun entry(key: Long, element: String, fraction: String) =
    """{"key": $key, "elementId": "$element", "elementType": "TASK", "processInstanceKey": 1, "createdAt": "2026-12-30T15:14:12$fraction", "inputVariables": {}}"""

  private fun row(key: Long, type: ProcessType) =
    ProcessInstanceRef(key = key, processDefinitionKey = 1, version = 1, createdAt = Instant.EPOCH, state = ProcessInstanceState.ACTIVE, processType = type, variables = emptyMap())
}
