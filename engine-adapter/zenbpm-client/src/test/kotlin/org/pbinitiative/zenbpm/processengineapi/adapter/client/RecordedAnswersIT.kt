/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

/**
 * Holds the recorded answers to the engine: each still has the fields and types the engine answers with. After the engine pin moved,
 * record them again and read the difference:
 *
 * ```
 * ./mvnw -pl engine-adapter/zenbpm-client -am clean verify -Dit.test=RecordedAnswersIT -Dzenbpm.record \
 *   -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
 * ```
 */
internal class RecordedAnswersIT {

  private val engine = EngineRequests(ZenBpmEngineContainer.shared().restAddress)
  private val json = JsonMapper()
  private var stream: ZenBpmJobStream? = null

  @AfterEach
  fun close() {
    stream?.close()
  }

  @Test
  fun `the recorded answers have the shape of the engine's`() {
    val answers = answers()

    if (System.getProperty("zenbpm.record") != null) {
      answers.forEach { (name, answer) ->
        Path.of(RecordedAnswers.DIRECTORY, "$name.json").createParentDirectories().writeText(answer.trimEnd() + "\n")
      }
      return
    }
    assertThat(answers).allSatisfy { name, answer ->
      assertThat(shape(json.readTree(RecordedAnswers.read(name)))).isEqualTo(shape(json.readTree(answer)))
    }
  }

  private fun answers(): Map<String, String> = buildMap {
    fun HttpResponse<String>.recordedAs(name: String, status: Int = 200): JsonNode {
      assertThat(statusCode()).describedAs("%s: %s", name, body()).isEqualTo(status)
      put(name, body())
      return json.readTree(body())
    }

    engine.get("/system/status").recordedAs("status")
    engine.get("/system/health/ready").recordedAs("ready")

    val process = TestModel.bpmn("service-task")
    val definition = engine.deploy("/v1/process-definitions", process).recordedAs("process-deployed", 201)["processDefinitionKey"].longValue()
    engine.get("/v1/process-definitions/$definition").recordedAs("process-definition")
    engine.get("/v1/process-definitions?bpmnProcessId=${process.id}").recordedAs("process-definitions")

    val instance = engine.post(
      "/v1/process-instances",
      """{"bpmnProcessId":"${process.id}","businessKey":"order-4711","variables":{"order":4711,"amount":12.5,"express":true,"note":null,"items":[{"name":"a"}]}}""",
    ).recordedAs("instance-started", 201)["key"].longValue()
    engine.post("/v1/modify/start-process-instance", """{"processDefinitionKey":$definition,"startingElementIds":["task"],"variables":{"order":1}}""")
      .recordedAs("instance-started-at-element", 201)
    engine.get("/v1/process-instances/$instance").recordedAs("instance")
    engine.get("/v1/process-instances?bpmnProcessId=${process.id}").recordedAs("instances")

    val jobs = "/v1/jobs?jobType=${process.id}&processInstanceKey=$instance"
    val job = engine.get(jobs).recordedAs("jobs")["partitions"].flatMap { it["items"] }.single()["key"].longValue()
    engine.post("/v1/jobs/$job/assign", """{"assignee":"jane"}""")
    engine.post("/v1/jobs/$job/fail", """{"message":"not today","retryBackoff":"PT1H"}""")
    engine.get("/v1/jobs/$job").recordedAs("job-that-failed-once")
    engine.post("/v1/jobs/$job/fail", """{"message":"never","retries":0,"variables":{"reason":"closed"}}""")
    engine.get("/v1/process-instances/$instance/history").recordedAs("history")
    engine.get("/v1/process-instances/$instance/incidents").recordedAs("incidents")

    engine.post("/v1/jobs/${deliver(process)}/extend-lock", """{"clientId":"$CLIENT_ID","lockDuration":"PT1H"}""").recordedAs("lock-extended")

    val startedByMessage = TestModel.bpmn("started-by-message").also { engine.deploy("/v1/process-definitions", it) }
    engine.post("/v1/messages", """{"messageName":"${startedByMessage.id}"}""").recordedAs("message-started", 201)
    engine.post("/v1/messages", """{"messageName":"nobody-waits-for-this"}""").recordedAs("error", 404)

    val decisions = TestModel.dmn("result-shapes")
    engine.deploy("/v1/dmn-resource-definitions", decisions).recordedAs("decisions-deployed", 201)
    fun evaluate(decision: String, score: Int) = engine.post(
      "/v1/decision-definitions/${decisions.id}-$decision/evaluate",
      """{"bindingType":"latest","variables":{"score":$score}}""",
    )
    evaluate("object", 12).recordedAs("decision-object")
    evaluate("list", 12).recordedAs("decision-list")
    evaluate("value", 12).recordedAs("decision-value")
    evaluate("object", 2).recordedAs("decision-null")
  }

  /** Gives the open job of a process a lock, and returns its key. The stream stays open, for its end would take the lock away. */
  private fun deliver(process: TestModel): Long {
    val container = ZenBpmEngineContainer.shared()
    val jobs = ReceivedJobs()
    stream = ZenBpmJobStream(ZenBpmClientConfiguration(container.restAddress, container.grpcAddress, CLIENT_ID)).also {
      it.subscribe(process.id, Duration.ofMinutes(1), 1)
      it.open(jobs)
    }
    eventually { jobs.all.isNotEmpty() }
    return jobs.all.single().key
  }

  /** Every field with its type; what a list holds counts once, however long it is. */
  private fun shape(node: JsonNode, path: String = ""): Set<String> = when {
    node.isObject -> node.properties().flatMap { (name, value) -> shape(value, "$path.$name") }.toSet() + "$path: object"
    node.isArray -> node.flatMap { shape(it, "$path[]") }.toSet() + "$path: array"
    else -> setOf("$path: ${node.nodeType}")
  }

  private companion object {
    const val CLIENT_ID = "recorded-answers-it"
  }
}
