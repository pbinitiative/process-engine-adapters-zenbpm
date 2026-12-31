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
  fun `the instance around a sub-process that has ended is on its way as long as it waits there, however often it looks the same`() {
    // The engine writes the end of a sub-process first, and what follows from it in the instance around with a second write.
    engine(
      instance = { row(1, if (it < 6) token("TokenStateWaiting", 11) else token("TokenStateWaiting", 12)) },
      children = { listOf(subProcess(20, "completed")) },
      history = listOf(entry(11, "SUB_PROCESS"), entry(12, "SERVICE_TASK", "13.000")),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(7)
    }
  }

  @Test
  fun `the instance around an event sub-process that has ended is on its way as long as nothing else in it is active`() {
    engine(instance = { row(1, state = if (it < 6) "active" else "completed") }, children = { listOf(subProcess(2, "completed")) }, elements = mapOf(2 to "aside")) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(6)
    }
  }

  @Test
  fun `an instance without an active element of its own rests while an event sub-process goes on beside one that has ended`() {
    engine(instance = { row(1) }, children = { listOf(subProcess(20, "completed"), subProcess(21, "failed")) }, elements = mapOf(20 to "aside", 21 to "aside")) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(2)
    }
  }

  @Test
  fun `an instance rests in a sub-process that has not ended, whatever ended before it or beside it`() {
    // Of three the first belongs to an earlier round, the second to the token, and the third is an event sub-process that came later.
    engine(
      instance = { row(1, token("TokenStateWaiting", 21), token("TokenStateWaiting", 22)) },
      children = { listOf(subProcess(20, "completed", "12.780"), subProcess(23, "failed", "12.780"), subProcess(24, "completed", "12.781")) },
      history = listOf(entry(11, "SUB_PROCESS", "12.700"), entry(21, "SUB_PROCESS", "12.780"), entry(22, "USER_TASK", "12.780")),
      elements = mapOf(24 to "aside"),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(2)
    }
  }

  @Test
  fun `the end of a sub-process is seen beside another one that goes on`() {
    engine(
      instance = { row(1, token("TokenStateWaiting", 11), if (it < 6) token("TokenStateWaiting", 12) else token("TokenStateWaiting", 13)) },
      children = { listOf(subProcess(21, "failed", "12.790"), subProcess(22, "completed", "12.810")) },
      history = listOf(entry(11, "SUB_PROCESS", "12.789"), entry(12, "SUB_PROCESS", "12.809"), entry(13, "SERVICE_TASK", "13.000")),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(7)
    }
  }

  @Test
  fun `an instance rests in the second of two items, also when the engine began it in the millisecond in which it created the first`() {
    // The engine makes the keys of all items before it begins with the first one, and its times have milliseconds.
    engine(
      instance = { row(1, token("TokenStateWaiting", 12)) },
      children = { listOf(subProcess(20, "completed", "12.780"), subProcess(21, "failed", "12.780")) },
      history = listOf(entry(11, "SUB_PROCESS", "12.779", "12.900"), entry(12, "SUB_PROCESS", "12.780")),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(2)
    }
  }

  @Test
  fun `an instance rests in a sub-process, also when a process it called in the same millisecond has ended`() {
    // The first child is a sub-process of an earlier round, without which nobody would ask what the token waits for.
    engine(
      instance = { row(1, token("TokenStateWaiting", 11)) },
      children = { listOf(subProcess(9, "completed", "12.700"), row(20, state = "completed", parent = 1), subProcess(21, "failed", "12.780")) },
      history = listOf(entry(8, "SUB_PROCESS", "12.700", "12.750"), entry(11, "SUB_PROCESS", "12.780")),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(2)
    }
  }

  @Test
  fun `an instance rests in a sub-process, also when an event sub-process ended before it was entered`() {
    // The history has no entry for an event sub-process. The model tells it from the one the token waits for.
    engine(
      instance = { row(1, token("TokenStateWaiting", 11)) },
      children = { listOf(subProcess(9, "completed", "12.780"), subProcess(12, "completed", "12.700"), subProcess(21, "failed", "12.780")) },
      history = listOf(entry(11, "SUB_PROCESS", "12.780")),
      elements = mapOf(9 to "aside", 12 to "aside"),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(2)
    }
  }

  @Test
  fun `the end of a sub-process is seen behind one that had no items and so no child`() {
    engine(
      instance = { row(1, if (it < 6) token("TokenStateWaiting", 12) else token("TokenStateWaiting", 13)) },
      children = { listOf(subProcess(22, "completed", "12.810")) },
      history = listOf(entry(11, "SUB_PROCESS", "12.789", "12.790"), entry(12, "SUB_PROCESS", "12.809"), entry(13, "SERVICE_TASK", "13.000")),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(7)
    }
  }

  @Test
  fun `the end of a sub-process is seen in the millisecond in which one without items ended before it`() {
    engine(
      instance = { row(1, if (it < 6) token("TokenStateWaiting", 12) else token("TokenStateWaiting", 13)) },
      children = { listOf(subProcess(22, "completed", "12.780")) },
      history = listOf(entry(11, "SUB_PROCESS", "12.780", "12.780", element = "empty"), entry(12, "SUB_PROCESS", "12.780"), entry(13, "SERVICE_TASK", "13.000", element = "task")),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(7)
    }
  }

  @Test
  fun `an instance rests in a sub-process, also when a multi-instance task was entered in the same millisecond and has ended`() {
    // The body of the task is a child as well, and its entry in the history is that of a task.
    engine(
      instance = { row(1, token("TokenStateWaiting", 11)) },
      children = { listOf(subProcess(9, "completed", "12.700"), subProcess(20, "completed", "12.780").replace("subprocess", "multiInstance"), subProcess(21, "failed", "12.780")) },
      history = listOf(entry(8, "SUB_PROCESS", "12.700", "12.750"), entry(10, "SERVICE_TASK", "12.780", "12.900", element = "task"), entry(11, "SUB_PROCESS", "12.780")),
      elements = mapOf(20 to "task"),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(2)
    }
  }

  @Test
  fun `the variables an event sub-process hands out are waited for while the instance stands elsewhere`() {
    engine(
      instance = { row(1, token("TokenStateWaiting", 11), variables = if (it < 6) "{}" else """{"given": null}""") },
      children = { listOf(subProcess(20, "completed")) }, history = listOf(entry(11, "SERVICE_TASK", element = "task")), elements = mapOf(20 to "event"),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(6)
    }
  }

  @Test
  fun `behind an error nobody caught the instance rests, whatever ended before it`() {
    listOf("e", "aside").forEach { ended ->
      looks.set(0)
      engine(instance = { row(1) }, children = { listOf(subProcess(20, "completed")) }, elements = mapOf(20 to ended), incidents = listOf(unhandledError())) { rest, _ ->
        rest.await { listOf(1) }

        assertThat(looks).describedAs(ended).hasValue(2)
      }
    }
  }

  @Test
  fun `the end of an event sub-process is followed by that of the instance, also when an incident was resolved before`() {
    engine(
      instance = { row(1, state = if (it < 6) "active" else "completed") }, children = { listOf(subProcess(2, "completed")) }, elements = mapOf(2 to "aside"), incidents = listOf(unhandledError(resolved = true)),
    ) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(6)
    }
  }

  @Test
  fun `what the engine does not go on with is waited for once and for a short time only`() {
    val stuck = mapOf(
      "a running token of an instance that has failed" to { _: Int -> row(1, token("TokenStateRunning", 11), token("TokenStateFailed", 12), state = "failed") },
      "a sub-process that has ended, and nothing follows" to { _: Int -> row(1, token("TokenStateWaiting", 11)) },
    )
    stuck.forEach { (what, instance) ->
      engine(instance, children = { listOf(subProcess(20, "completed")) }, history = listOf(entry(11, "SUB_PROCESS"))) { rest, _ ->
        val begun = System.nanoTime()

        val log = logged { rest.await { listOf(1) } }

        assertThat(Duration.ofNanos(System.nanoTime() - begun)).describedAs(what).isBetween(Duration.ofSeconds(2), Duration.ofSeconds(10))
        assertThat(log).describedAs(what).contains("PROCESS-ENGINE-ZENBPM-504", "[1]").doesNotContain("PROCESS-ENGINE-ZENBPM-503")
        looks.set(0)
        assertThat(logged { rest.await { listOf(1) } }).describedAs(what).isEmpty()
        assertThat(looks).describedAs(what).hasValue(2)
      }
    }
  }

  @Test
  fun `a token that runs in an instance that has failed is waited for as long as something moves`() {
    engine(instance = { if (it < 6) row(1, token("TokenStateRunning", 10 + it), state = "failed") else row(1, token("TokenStateWaiting", 20), state = "failed") }) { rest, _ ->
      rest.await { listOf(1) }

      assertThat(looks).hasValue(6)
    }
  }

  @Test
  fun `the task of an instance is asked for again when a node does not know it yet, and so is the instance around it`() {
    val asked = AtomicInteger()
    val engine = FakeEngine {
      when (it.requestURI.path) {
        "/v1/jobs/7" -> if (asked.incrementAndGet() < 3) it.answer(404) else it.answer(200, JOB)
        "/v1/process-instances/2" -> it.answer(200, row(2, state = "completed", parent = 1))
        else -> if (looks.incrementAndGet() < 3) it.answer(404) else it.answer(200, row(1, state = "completed"))
      }
    }
    engine.rest { rest, _ ->
      rest.awaitAround("7")

      assertThat(asked).hasValue(5)
      assertThat(looks).hasValueGreaterThanOrEqualTo(4)
    }
  }

  @Test
  fun `a model that cannot be read ends the wait with a warning and no failure`() {
    engine(instance = { row(1, token("TokenStateWaiting")) }, children = { listOf(subProcess(20, "completed")) }, model = "<definitions>") { rest, _ ->
      assertThat(logged { rest.await { listOf(1) } }).contains("PROCESS-ENGINE-ZENBPM-503")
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

  /**
   * Instance 1, which may have called instance 2, each as the number of the look says. A look begins with instance 1.
   *
   * @param elements the element of the model a child is of, by its key. Without one it is the sub-process "e"
   */
  private fun engine(
    instance: (Int) -> String?,
    children: (Int) -> List<String> = { emptyList() },
    child: (Int) -> String = { children(it).single { row -> "\"state\": \"completed\"" !in row } },
    timeout: Duration = Duration.ofSeconds(30),
    history: List<String> = emptyList(),
    elements: Map<Int, String> = emptyMap(),
    incidents: List<String> = emptyList(),
    model: String = MODEL,
    test: (EngineAtRest, FakeEngine) -> Unit,
  ) =
    FakeEngine {
      when (it.requestURI.path) {
        "/v1/process-instances/1" -> instance(looks.incrementAndGet())?.let { row -> it.answer(200, row) } ?: it.answer(404)
        "/v1/process-instances/1/history" -> it.answer(200, """{"items": [${history.joinToString()}], "count": ${history.size}, "page": 1, "size": 100, "totalCount": ${history.size}}""")
        "/v1/process-instances/1/incidents" -> it.answer(200, """{"items": [${incidents.joinToString()}], "count": ${incidents.size}, "page": 1, "size": 100, "totalCount": ${incidents.size}}""")
        "/v1/process-definitions/2" -> it.answer(200, """{"key": 2, "version": 1, "bpmnProcessId": "p", "bpmnData": "${model.replace("\"", "\\\"")}"}""")
        "/v1/process-instances/2", "/v1/process-instances/21", "/v1/process-instances/23" -> it.answer(200, child(looks.get()))
        "/v1/jobs/7" -> it.answer(200, JOB)
        in Regex("/v1/process-instances/\\d+/history") -> {
          val element = elements[it.requestURI.path.split('/')[3].toInt()] ?: "e"
          it.answer(200, """{"items": [${entry(500, "START_EVENT", element = if (element == "task") element else "$element-start")}], "count": 1, "page": 1, "size": 100, "totalCount": 1}""")
        }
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

  private fun entry(key: Int, type: String, second: String = "12.780", end: String? = null, element: String = "e") =
    """{"key": $key, "processInstanceKey": 1, "elementId": "$element", "elementType": "$type", "createdAt": "2026-12-30T15:14:${second}Z", ${end?.let { "\"completedAt\": \"2026-12-30T15:14:${it}Z\", " }.orEmpty()}"inputVariables": {}}"""

  private fun subProcess(key: Int, state: String, second: String = "12.780") = row(key, state = state, parent = 1).replace("callActivity", "subprocess").replace("12.78Z", "${second}Z")

  private fun row(key: Int, vararg tokens: String, state: String = "active", parent: Int? = null, variables: String = "{}") =
    """{"key": $key, "processDefinitionKey": 2, "version": 1, "createdAt": "2026-12-30T15:14:12.78Z", "state": "$state", "processType": "${if (parent == null) "default" else "callActivity"}",
      ${parent?.let { "\"parentProcessInstanceKey\": $it," }.orEmpty()} "variables": $variables, "activeElementInstances": [${tokens.joinToString()}]}"""

  private fun unhandledError(resolved: Boolean = false) = """{"key": 90, "elementInstanceKey": 12, "elementId": "end", "processInstanceKey": 1, "message": "m", "createdAt": "2026-12-30T15:14:13Z"${if (resolved) ", \"resolvedAt\": \"2026-12-30T15:14:14Z\"" else ""}}"""

  private operator fun Regex.contains(text: String) = matches(text)

  private companion object {
    const val JOB = """{"key": 7, "type": "t", "state": "completed", "elementId": "task", "elementType": "SERVICE_TASK", "elementInstanceKey": 9, "processInstanceKey": 2, "createdAt": "2026-12-30T15:14:12Z", "inputVariables": {}}"""

    /** The sub-processes "e" and "empty", and two that begin with an event: "aside", and "event", which hands out the variable "given". */
    const val MODEL = "<definitions><process id=\"p\"><subProcess id=\"e\"><startEvent id=\"e-start\"/></subProcess><subProcess id=\"empty\"><startEvent id=\"empty-start\"/></subProcess><serviceTask id=\"task\"/>" +
      "<subProcess id=\"event\" triggeredByEvent=\"true\"><extensionElements><ioMapping><output source=\"=1\" target=\"given\"/></ioMapping></extensionElements><startEvent id=\"event-start\"/></subProcess>" +
      "<subProcess id=\"aside\" triggeredByEvent=\"true\"><startEvent id=\"aside-start\"/></subProcess></process></definitions>"
  }
}
