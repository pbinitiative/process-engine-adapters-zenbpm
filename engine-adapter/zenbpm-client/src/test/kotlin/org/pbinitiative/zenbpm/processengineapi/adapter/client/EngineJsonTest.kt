/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.HistoryEntry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.IncidentRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageOutcome
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessDefinitionRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import java.time.Instant

/** Reads the answers [RecordedAnswersIT] recorded from the pinned engine, and changed copies of them. */
internal class EngineJsonTest {

  private val json = EngineJson(JacksonVariablesConverter())

  @Test
  fun `the status names version and commit`() {
    val status = read<SystemStatus>("status")

    assertThat(status.build.version).isEqualTo("v1.11.0")
    assertThat(status.git.commitId).hasSize(12)
    assertThat(read<Health>("ready").reasons.orEmpty()).isEmpty()
  }

  @Test
  fun `deployments and definitions`() {
    val key = read<ProcessDefinitionCreated>("process-deployed").key

    assertThat(key).isGreaterThan(1L shl 53)
    assertThat(read<DmnResourceDefinitionCreated>("decisions-deployed").key).isGreaterThan(1L shl 53)
    val definition = read<ProcessDefinitionRef>("process-definition")
    assertThat(definition.key).isEqualTo(key)
    assertThat(definition.version).isEqualTo(1)
    assertThat(definition.archivedAt).isNull()
    assertThat(definition.bpmnData).contains("<bpmn:process id=\"${definition.bpmnProcessId}\"")
    assertThat(page<ProcessDefinitionRef>("process-definitions").items).containsExactly(definition.copy(bpmnData = null))
  }

  @Test
  fun `a started instance with its variables and tokens`() {
    val instance = read<ProcessInstanceRef>("instance-started")

    assertThat(instance.key).isGreaterThan(1L shl 53)
    assertThat(instance.businessKey).isEqualTo("order-4711")
    assertThat(instance.state).isEqualTo(ProcessInstanceState.ACTIVE)
    assertThat(instance.processType).isEqualTo(ProcessType.DEFAULT)
    assertThat(instance.parentProcessInstanceKey).isNull()
    assertThat(instance.createdAt).isBetween(Instant.parse("2026-12-01T00:00:00Z"), Instant.now())
    assertThat(instance.variables).isEqualTo(
      mapOf("order" to 4711, "amount" to 12.5, "express" to true, "note" to null, "items" to listOf(mapOf("name" to "a")))
    )
    assertThat(instance.activeElementInstances.orEmpty().map { it.elementId }).containsExactly("task")
    assertThat(read<ProcessInstanceRef>("instance")).isEqualTo(instance)
  }

  @Test
  fun `a start at an element is answered without tokens and without the process id`() {
    val instance = read<ProcessInstanceRef>("instance-started-at-element")

    assertThat(RecordedAnswers.read("instance-started-at-element")).contains("\"activeElementInstances\":null")
    assertThat(instance.activeElementInstances).isNull()
    assertThat(instance.bpmnProcessId).isNull()
    assertThat(instance.variables).isEqualTo(mapOf("order" to 1))
  }

  @Test
  fun `a page of instances`() {
    val page = json.readPartitionedPage(RecordedAnswers.read("instances"), ProcessInstanceRef::class.java, page = 1, size = 10)

    assertThat(page.items).hasSize(2).allMatch { it.incidentCount == 0 && it.activeElementInstances == null }
    assertThat(page.totalCount).isEqualTo(2)
    assertThat(page.last).isTrue()
  }

  @Test
  fun `a page of jobs, and a job that failed once`() {
    val job = json.readPartitionedPage(RecordedAnswers.read("jobs"), JobRef::class.java, page = 1, size = 10).items.single()

    assertThat(job.state).isEqualTo(JobState.ACTIVE)
    assertThat(job.elementType).isEqualTo("SERVICE_TASK")
    assertThat(job.inputVariables).containsEntry("order", 4711).containsEntry("note", null)
    assertThat(job.taskHeaders).isEqualTo(mapOf("url" to "https://example.com/charge"))
    assertThat(job.retries).isEqualTo(3)
    assertThat(job.deliveryToken).isEqualTo(0)
    assertThat(job.assignee.orEmpty()).isEmpty()
    assertThat(job.listenerEventType).isNull()

    val failed = read<JobRef>("job-that-failed-once")
    assertThat(failed.key).isEqualTo(job.key)
    assertThat(failed.assignee).isEqualTo("jane")
    assertThat(failed.retries).isEqualTo(2)
    assertThat(failed.attempts).isEqualTo(1)
    assertThat(failed.lastFailureMessage).isEqualTo("not today")
    assertThat(failed.retryAt).isAfter(failed.createdAt)
  }

  @Test
  fun `a job of an element without headers has none`() {
    val job = JsonMapper().readTree(RecordedAnswers.read("job-that-failed-once")) as ObjectNode

    assertThat(read(job.deepCopy().putNull("taskHeaders").toString(), JobRef::class.java).taskHeaders).isEmpty()
    assertThat(read(job.without<ObjectNode>("taskHeaders").toString(), JobRef::class.java).taskHeaders).isEmpty()
  }

  @Test
  fun `an extended lock`() {
    assertThat(read<LockExtendedAnswer>("lock-extended").lockUntil).isAfter(read<JobRef>("job-that-failed-once").createdAt)
  }

  @Test
  fun `the history and the incidents of an instance`() {
    val history = page<HistoryEntry>("history").items

    assertThat(history.map { it.elementId }).containsExactlyInAnyOrder("start", "to-task", "task")
    assertThat(history.single { it.elementId == "start" }.completedAt).isNotNull()
    val incident = page<IncidentRef>("incidents").items.single()
    assertThat(incident.elementId).isEqualTo("task")
    assertThat(incident.message).contains("never")
    assertThat(incident.jobKey).isNotNull()
    assertThat(incident.resolvedAt).isNull()
  }

  @Test
  fun `a message, and an error`() {
    val started = read<MessageResult>("message-started")

    assertThat(started.outcome).isEqualTo(MessageOutcome.STARTED)
    assertThat(started.processInstanceKey).isGreaterThan(1L shl 53)
    assertThat(read<MessageResult>("{}", MessageResult::class.java)).isEqualTo(MessageResult())
    val error = read<ErrorAnswer>("error")
    assertThat(error.code).isEqualTo("NOT_FOUND")
    assertThat(error.message).isNotBlank()
  }

  @Test
  fun `a decision gives an object, a list, a bare value or nothing`() {
    fun output(name: String) = json.readDecision(RecordedAnswers.read(name)).also { assertThat(it.decisionInstanceKey).isPositive() }.output

    assertThat(output("decision-object").asMap()).isEqualTo(mapOf("discount" to 20, "reason" to "high"))
    assertThat(output("decision-list").entries()?.map { it.asMap() }).isEqualTo(listOf(mapOf("discount" to 10), mapOf("discount" to 2.5)))
    assertThat(output("decision-value").convertTo(String::class.java)).isEqualTo("a bare value")
    assertThat(output("decision-null").isNull).isTrue()
  }

  @Test
  fun `the decision that was asked for is the first one, with the names of its outputs when a rule matched`() {
    fun decision(name: String, change: (String) -> String = { it }) = json.readDecision(change(RecordedAnswers.read(name))).decision

    val evaluated = decision("decision-object")
    assertThat(evaluated.id).startsWith("result-shapes-").endsWith("-object")
    assertThat(evaluated.name to evaluated.type).isEqualTo("Object" to DecisionType.DECISION_TABLE)
    assertThat(evaluated.id).isEqualTo("${evaluated.resourceId}-object")
    assertThat(evaluated.resourceKey).isGreaterThan(1L shl 53)
    assertThat(evaluated.outputNames).containsExactly("discount", "reason")
    assertThat(decision("decision-null").outputNames).isNull()
    assertThat(decision("decision-value").type to decision("decision-value").outputNames).isEqualTo(DecisionType.LITERAL_EXPRESSION to null)
    assertThat(decision("decision-value") { it.replace("LITERAL_EXPRESSION", "CONTEXT") }.type).isEqualTo(DecisionType.CONTEXT)
    assertThat(decision("decision-value") { it.replace("LITERAL_EXPRESSION", "BOXED_LIST") }.type).isEqualTo(DecisionType.UNKNOWN)

    val required = RecordedAnswers.read("decision-list").substringAfter("\"evaluatedDecisions\":[").substringBeforeLast("]}")
    assertThat(decision("decision-value") { it.replaceFirst("\"matchedRules\":[]}", "\"matchedRules\":[]},$required") }.name).isEqualTo("Value")
  }

  @ParameterizedTest
  @ValueSource(strings = ["decisionInstanceKey", "decisionOutput", "evaluatedDecisions"])
  fun `an evaluation that lacks what the contract promises is unreadable, and a missing output is not the output null`(field: String) {
    val answer = JsonMapper().readTree(RecordedAnswers.read("decision-object")) as ObjectNode

    assertThatThrownBy { json.readDecision(answer.without<ObjectNode>(field).toString()) }.isInstanceOf(UnreadableAnswer::class.java).hasMessageContaining(field)
  }

  @Test
  fun `so is one that names no decision, or one without an id`() {
    val answer = JsonMapper().readTree(RecordedAnswers.read("decision-object")) as ObjectNode

    (answer["evaluatedDecisions"][0] as ObjectNode).remove("decisionId")
    assertThatThrownBy { json.readDecision(answer.toString()) }.isInstanceOf(UnreadableAnswer::class.java).hasMessageContaining("decisionId")
    assertThatThrownBy { json.readDecision(answer.apply { putArray("evaluatedDecisions") }.toString()) }.isInstanceOf(UnreadableAnswer::class.java).hasMessageContaining("empty")
  }

  /** A rule that is `null` would be read as no rule at all, which says something else about the output. */
  @Test
  fun `so is one with an empty place in a list`() {
    fun answer() = JsonMapper().readTree(RecordedAnswers.read("decision-object")) as ObjectNode
    fun ObjectNode.rules() = this["evaluatedDecisions"][0]["matchedRules"] as ArrayNode
    val places = mapOf(
      "evaluatedDecisions" to answer().apply { (this["evaluatedDecisions"] as ArrayNode).insertNull(0) },
      "matchedRules" to answer().apply { rules().insertNull(0) },
      "evaluatedOutputs" to answer().apply { (rules()[0]["evaluatedOutputs"] as ArrayNode).insertNull(0) },
    )

    for ((field, answer) in places) {
      assertThatThrownBy { json.readDecision(answer.toString()) }.describedAs(field).isInstanceOf(UnreadableAnswer::class.java).hasMessageContaining(field)
    }
    assertThatThrownBy { json.readPage("""{"items":[null],"totalCount":1}""", ProcessDefinitionCreated::class.java, page = 1, size = 10) }.isInstanceOf(UnreadableAnswer::class.java)
  }

  @ParameterizedTest
  @ValueSource(strings = ["job-that-failed-once", "instance", "instance-started-at-element"])
  fun `a field the adapter does not know is ignored`(name: String) {
    val type = if (name.startsWith("job")) JobRef::class.java else ProcessInstanceRef::class.java
    val extended = RecordedAnswers.read(name).replaceFirst("{", """{"addedByANewerEngine":{"a":[1]},""")

    assertThat(json.read(extended, type)).isEqualTo(json.read(RecordedAnswers.read(name), type))
  }

  @ParameterizedTest
  @ValueSource(strings = ["key", "type", "state", "elementId", "elementType", "elementInstanceKey", "processInstanceKey", "createdAt", "inputVariables"])
  fun `a field the contract promises must be there, and must not be null`(field: String) {
    val job = JsonMapper().readTree(RecordedAnswers.read("job-that-failed-once")) as ObjectNode

    assertThatThrownBy { read(job.deepCopy().putNull(field).toString(), JobRef::class.java) }
      .isInstanceOf(UnreadableAnswer::class.java)
      .hasMessageContaining(field)
    assertThatThrownBy { read(job.without<ObjectNode>(field).toString(), JobRef::class.java) }
      .isInstanceOf(UnreadableAnswer::class.java)
  }

  @ParameterizedTest
  @ValueSource(strings = ["12.5", "\"12\"", "\"\"", "true", "99999999999999999999"])
  fun `a key is a whole number`(key: String) {
    assertThatThrownBy { read("""{"processDefinitionKey":$key}""", ProcessDefinitionCreated::class.java) }
      .isInstanceOf(UnreadableAnswer::class.java)
  }

  @Test
  fun `a key above 2 to the power of 53 is read exactly`() {
    assertThat(read("""{"processDefinitionKey":2137950562828681227}""", ProcessDefinitionCreated::class.java).key).isEqualTo(2137950562828681227)
  }

  @Test
  fun `a state the adapter does not know becomes UNKNOWN and leaves the rest of the page readable`() {
    val jobs = RecordedAnswers.read("jobs").replace("\"state\":\"active\"", "\"state\":\"suspended\"")
    val instances = RecordedAnswers.read("instances").replaceFirst("\"state\":\"active\"", "\"state\":\"suspended\"")
      .replaceFirst("\"processType\":\"default\"", "\"processType\":\"adHoc\"")

    assertThat(json.readPartitionedPage(jobs, JobRef::class.java, 1, 10).items.map { it.state }).containsExactly(JobState.UNKNOWN)
    val read = json.readPartitionedPage(instances, ProcessInstanceRef::class.java, 1, 10).items
    assertThat(read.map { it.state }).containsExactlyInAnyOrder(ProcessInstanceState.UNKNOWN, ProcessInstanceState.ACTIVE)
    assertThat(read.map { it.processType }).containsExactlyInAnyOrder(ProcessType.UNKNOWN, ProcessType.DEFAULT)
    assertThat(read("""{"outcome":"buffered"}""", MessageResult::class.java).outcome).isEqualTo(MessageOutcome.UNKNOWN)
  }

  @ParameterizedTest
  @CsvSource("active, ACTIVE", "completed, COMPLETED", "terminated, TERMINATED", "failed, FAILED")
  fun `every state of a job and of an instance has its constant`(state: String, name: String) {
    val job = RecordedAnswers.read("job-that-failed-once").replace("\"state\":\"active\"", "\"state\":\"$state\"")
    val instance = RecordedAnswers.read("instance").replaceFirst("\"state\":\"active\"", "\"state\":\"$state\"")

    assertThat(read(job, JobRef::class.java).state).isEqualTo(JobState.valueOf(name))
    assertThat(read(instance, ProcessInstanceRef::class.java).state).isEqualTo(ProcessInstanceState.valueOf(name))
  }

  @ParameterizedTest
  @CsvSource("default, DEFAULT", "multiInstance, MULTI_INSTANCE", "subprocess, SUBPROCESS", "callActivity, CALL_ACTIVITY")
  fun `every type of an instance has its constant`(type: String, name: String) {
    val instance = RecordedAnswers.read("instance").replace("\"processType\":\"default\"", "\"processType\":\"$type\"")

    assertThat(read(instance, ProcessInstanceRef::class.java).processType).isEqualTo(ProcessType.valueOf(name))
  }

  @ParameterizedTest
  @CsvSource(
    // items of partition 1 and 2, their totals, page, whether it is the last one with two items to a page
    "2, 2, 4, 2, 1, false", "2, 1, 3, 1, 1, false", "1, 2, 1, 3, 1, false", "2, 2, 2, 2, 1, true", "2, 0, 4, 2, 2, true", "1, 1, 9, 9, 1, true",
  )
  fun `a page of several partitions is the last one when it is that for each of them`(
    first: Int, second: Int, firstTotal: Long, secondTotal: Long, page: Int, last: Boolean,
  ) {
    fun partition(items: Int, total: Long) = List(items) { """{"processDefinitionKey":$it}""" }.joinToString(prefix = "{\"items\":[", postfix = "],\"totalCount\":$total}")
    val answer = """{"partitions":[${partition(first, firstTotal)},${partition(second, secondTotal)}],"totalCount":${firstTotal + secondTotal}}"""

    val read = json.readPartitionedPage(answer, ProcessDefinitionCreated::class.java, page, size = 2)

    assertThat(read.items).hasSize(first + second)
    assertThat(read.totalCount).isEqualTo(firstTotal + secondTotal)
    assertThat(read.last).isEqualTo(last)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "null", "[]", "<html>secret</html>", """{"key":"secret"}""", """{"variables":{"a":secret}}"""])
  fun `what an unreadable answer says quotes nothing of it`(answer: String) {
    assertThatThrownBy { read(answer, ProcessInstanceRef::class.java) }
      .isInstanceOf(UnreadableAnswer::class.java)
      .hasNoCause()
      .message().doesNotContain("secret").isNotBlank()
  }

  @Test
  fun `variables that a converter of the application's cannot read keep nothing else away, and what it throws is not quoted`() {
    val refusing = object : VariablesConverter by JacksonVariablesConverter() {
      override fun fromJson(json: String): Map<String, Any?> = throw IllegalStateException("secret")
    }
    val (expected, read) = listOf(json, EngineJson(refusing)).map { it.readPartitionedPage(RecordedAnswers.read("instances"), ProcessInstanceRef::class.java, 1, 10).items }

    assertThat(read.map { it.key }).isEqualTo(expected.map { it.key })
    assertThat("${read.first()}").contains("${read.first().key}").doesNotContain("secret")
    assertThatThrownBy { read.first().variables["order"] }.isInstanceOf(IllegalArgumentException::class.java).hasNoCause().hasMessageContaining("variables").hasMessageNotContaining("secret")
  }

  @Test
  fun `no variable makes a page unreadable, however deep it is nested and however long its name is`() {
    val deep = (1..100_000).joinToString("", postfix = "1" + "}".repeat(100_000)) { """{"a":""" }
    fun job(key: Int, variables: String) = """{"key":$key,"type":"t","state":"active","elementId":"e","elementType":"USER_TASK","elementInstanceKey":2,"processInstanceKey":3,""" +
      """"createdAt":"2026-12-31T10:00:00Z","inputVariables":$variables}"""

    val jobs = json.readPartitionedPage(
      """{"partitions":[{"items":[${job(1, deep)},${job(2, """{"${"n".repeat(60_000)}":1}""")}],"totalCount":2}],"totalCount":2}""", JobRef::class.java, 1, 10,
    ).items

    assertThat(jobs.map { it.key }).containsExactly(1, 2)
    assertThatThrownBy { jobs[0].inputVariables.size }.isInstanceOf(IllegalArgumentException::class.java)
    assertThat(jobs[1].inputVariables.values).containsExactly(1)
  }

  @Test
  fun `a request keeps the engine's names, leaves out what is null and keeps a variable that is null`() {
    val request = json.write("messageName" to "paid", "correlationKey" to null, "variables" to json.variables(mapOf("a" to null, "b" to 1)))

    assertThat(request).isEqualTo("""{"messageName":"paid","variables":{"a":null,"b":1}}""")
  }

  private inline fun <reified T : Any> read(name: String): T = read(RecordedAnswers.read(name), T::class.java)

  private inline fun <reified T : Any> page(name: String) = json.readPage(RecordedAnswers.read(name), T::class.java, page = 1, size = 10)

  private fun <T : Any> read(answer: String, type: Class<T>): T = json.read(answer, type)
}
