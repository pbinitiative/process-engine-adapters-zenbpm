/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageOutcome
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.everyPage
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant

/** Every method of the client against the pinned engine. How they fail is in [ZenBpmErrorsIT]. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ZenBpmRestClientIT {

  private val engine = ZenBpmEngineContainer.shared()
  private val client = ZenBpmRestClient(ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, "rest-client-it"))

  @AfterAll
  fun close() = client.close()

  @Test
  fun `status and readiness`() {
    val status = client.status()

    assertThat(status.version).isNotBlank()
    assertThat(status.commit).isNotBlank()
    assertThat(client.ready().ready).isTrue()
    assertThat(client.ready().reasons).isEmpty()
  }

  /** Why the reference page asks for a proxy. The stream of a client without any credentials is in [ZenBpmJobStreamIT]. */
  @Test
  fun `the engine asks for no credentials, and looks at none`() {
    val process = TestModel.bpmn("service-task")
    client.deployProcess(process.content)
    val stranger = ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, "stranger", headers = mapOf("Authorization" to "Bearer of-nobody"))

    val started = ZenBpmRestClient(stranger).use { it.startInstance(process.id).key }

    assertThat(client.instance(started)?.state).isEqualTo(ProcessInstanceState.ACTIVE)
  }

  @Test
  fun `a process is deployed once, and again when it changed`() {
    val process = TestModel.bpmn("service-task")

    val first = client.deployProcess(process.content)
    val same = client.deployProcess(process.content)
    val second = client.deployProcess(process.with("Waits at a service task", "Still waits").content)

    assertThat(first.created).isTrue()
    assertThat(same).isEqualTo(first.copy(created = false))
    assertThat(second.created).isTrue()
    val versions = client.processDefinitions(process.id)
    assertThat(versions.items.map { it.key to it.version }).containsExactly(first.key to 1, second.key to 2)
    assertThat(versions.last).isTrue()
    assertThat(client.processDefinitions(process.id, onlyLatest = true).items.map { it.key }).containsExactly(second.key)
    assertThat(client.processDefinitions("${process.id}-unknown").items).isEmpty()
  }

  @Test
  fun `a definition with its model, or nothing`() {
    val process = TestModel.bpmn("service-task")
    val key = client.deployProcess(process.content).key

    val definition = client.processDefinition(key)

    assertThat(definition?.bpmnProcessId).isEqualTo(process.id)
    assertThat(definition?.bpmnData).contains("<bpmn:process id=\"${process.id}\"")
    assertThat(client.processDefinition(1)).isNull()
  }

  @Test
  fun `decisions are deployed and evaluated`() {
    val decisions = TestModel.dmn("result-shapes")
    val deployed = client.deployDecisions(decisions.content)

    assertThat(deployed.created).isTrue()
    assertThat(client.deployDecisions(decisions.content)).isEqualTo(deployed.copy(created = false))
    assertThat(client.evaluateDecision("${decisions.id}-object", mapOf("score" to 12)).output.asMap()).isEqualTo(mapOf("discount" to 20, "reason" to "high"))
    assertThat(client.evaluateDecision("${decisions.id}-object", mapOf("score" to 2)).output.isNull).isTrue()
  }

  @Test
  fun `the decision with a version tag is evaluated, and not the latest one`() {
    val decisions = TestModel.dmn("result-shapes")
    val tag = """<extensionElements><versionTag value="tagged"/></extensionElements>"""
    client.deployDecisions(decisions.with("<variable id=\"valueVariable\"", "$tag<variable id=\"valueVariable\"").content)
    client.deployDecisions(decisions.with("a bare value", "a later value").content)

    assertThat(client.evaluateDecision("${decisions.id}-value").output.convertTo(String::class.java)).isEqualTo("a later value")
    assertThat(client.evaluateDecision("${decisions.id}-value", versionTag = "tagged").output.convertTo(String::class.java)).isEqualTo("a bare value")
  }

  @Test
  fun `an instance is started by the id of its process, with the latest version`() {
    val process = TestModel.bpmn("service-task")
    client.deployProcess(process.content)
    val latest = client.deployProcess(process.with("Waits at a service task", "Still waits").content).key

    val instance = client.startInstance(process.id, mapOf("order" to 1, "note" to null), businessKey = "${process.id}/1")

    assertThat(instance.processDefinitionKey).isEqualTo(latest)
    assertThat(instance.businessKey).isEqualTo("${process.id}/1")
    assertThat(instance.variables).isEqualTo(mapOf("order" to 1, "note" to null))
    assertThat(instance.activeElementInstances?.map { it.elementId }).containsExactly("task")
  }

  @Test
  fun `an instance is started by the key of an older version`() {
    val process = TestModel.bpmn("service-task")
    val first = client.deployProcess(process.content).key
    client.deployProcess(process.with("Waits at a service task", "Still waits").content)

    val instance = client.startInstance(first, businessKey = "a")

    assertThat(instance.version).isEqualTo(1)
    assertThat(instance.businessKey).isEqualTo("a")
  }

  @Test
  fun `an instance is started at an element`() {
    val process = TestModel.bpmn("service-task")
    val definition = client.deployProcess(process.content).key

    val instance = client.startInstanceAt(definition, listOf("task"), mapOf("order" to 1))

    assertThat(client.instance(instance.key)?.activeElementInstances?.map { it.elementId }).containsExactly("task")
    assertThat(client.instance(instance.key)?.variables).isEqualTo(mapOf("order" to 1))
    // It never entered the start event.
    assertThat(client.history(instance.key).items.map { it.elementId }).containsExactly("task")
  }

  @Test
  fun `an instance that does not exist is null`() {
    assertThat(client.instance(1)).isNull()
  }

  @Test
  fun `instances are found by every filter, page by page`() {
    val process = TestModel.bpmn("service-task")
    val definition = client.deployProcess(process.content).key
    val started = (1..5).map { client.startInstance(process.id, businessKey = "${process.id}/$it").key }
    client.completeJob(jobOf(started[0]).key)

    fun find(filter: InstanceFilter) = client.instances(filter).items.map { it.key }

    assertThat(find(InstanceFilter(bpmnProcessId = process.id))).isEqualTo(started.sorted())
    assertThat(find(InstanceFilter(processDefinitionKey = definition))).isEqualTo(started.sorted())
    assertThat(find(InstanceFilter(businessKey = "${process.id}/3"))).containsExactly(started[2])
    assertThat(find(InstanceFilter(bpmnProcessId = process.id, state = ProcessInstanceState.COMPLETED))).containsExactly(started[0])
    assertThat(find(InstanceFilter(parentProcessInstanceKey = started[0]))).isEmpty()
    val third = checkNotNull(client.instance(started[2])).createdAt
    assertThat(find(InstanceFilter(bpmnProcessId = process.id, createdFrom = third))).contains(started[2], started[4])
    assertThat(find(InstanceFilter(bpmnProcessId = process.id, createdFrom = Instant.now().plusSeconds(3600)))).isEmpty()
    assertThat(find(InstanceFilter(bpmnProcessId = process.id, elementId = "task"))).isEqualTo(started.drop(1).sorted())
    assertThat(find(InstanceFilter(bpmnProcessId = process.id, elementId = "end"))).containsExactly(started[0])
    assertThat(client.instances(InstanceFilter(bpmnProcessId = process.id), size = 2).last).isFalse()
    assertThat(everyPage { client.instances(InstanceFilter(bpmnProcessId = process.id, includeChildProcesses = true), it, size = 2) }.map { it.key }.toList())
      .isEqualTo(started.sorted())
  }

  @Test
  fun `a called process is always listed, and a sub-process only when it is asked for`() {
    val called = TestModel.bpmn("service-task")
    val calling = TestModel.bpmn("has-child-processes").with("called-process", called.id)
    client.deployProcess(called.content)
    client.deployProcess(calling.content)
    val parent = client.startInstance(calling.id).key

    fun children(all: Boolean?) =
      client.instances(InstanceFilter(parentProcessInstanceKey = parent, includeChildProcesses = all)).items.map { it.processType }

    assertThat(children(all = null)).containsExactly(ProcessType.CALL_ACTIVITY)
    assertThat(children(all = false)).containsExactly(ProcessType.CALL_ACTIVITY)
    assertThat(children(all = true)).containsExactlyInAnyOrder(ProcessType.CALL_ACTIVITY, ProcessType.SUBPROCESS)
  }

  @Test
  fun `variables are set beside the others`() {
    val instance = start().processInstanceKey

    client.setVariables(instance, mapOf("a" to 2, "c" to null, "d" to listOf(1)))

    assertThat(client.instance(instance)?.variables).isEqualTo(mapOf("a" to 2, "b" to "x", "c" to null, "d" to listOf(1)))
  }

  @ParameterizedTest
  @ValueSource(strings = ["plain", "with space", "a+b", "a/b", "ä€", "a?b#c", "a;b", ".", "100%", "a%2Fb", "%€", "%2525", "%/"])
  fun `a variable is deleted, whatever its name`(name: String) {
    val instance = start().processInstanceKey
    client.setVariables(instance, mapOf(name to 1))

    assertThat(client.deleteVariable(instance, name)).isTrue()

    assertThat(client.instance(instance)?.variables).isEqualTo(mapOf("a" to 1, "b" to "x"))
    assertThat(client.deleteVariable(instance, name)).isFalse()
  }

  /** Their escapes hold no letter, which is how the client makes the engine read the path as it was sent. */
  @ParameterizedTest
  @ValueSource(strings = ["%", "%%", "% ", "%\""])
  fun `a variable cannot be deleted when its name is a percent sign and little else`(name: String) {
    val instance = start().processInstanceKey
    client.setVariables(instance, mapOf(name to 1))

    assertThatThrownBy { client.deleteVariable(instance, name) }.isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) {
      assertThat(it.status).isEqualTo(400)
    }
  }

  @Test
  fun `the history is read from its beginning, page by page`() {
    val job = start()
    client.completeJob(job.key)

    val history = everyPage { client.history(job.processInstanceKey, it, size = 2) }.toList()

    assertThat(history.map { it.elementId }).containsExactlyInAnyOrder("start", "to-task", "task", "to-end", "end")
    assertThat(history.map { it.createdAt }).isSorted()
    assertThat(client.history(1).items).isEmpty()
  }

  @Test
  fun `a failure without a retry left is an incident`() {
    val job = start()

    client.failJob(job.key, JobFailure(message = "never", retries = 0, variables = mapOf("reason" to "closed")))

    assertThat(client.incidents(job.processInstanceKey).items.map { it.jobKey }).containsExactly(job.key)
    assertThat(client.job(job.key)?.state).isEqualTo(JobState.FAILED)
    assertThat(client.job(job.key)?.outputVariables).isEqualTo(mapOf("reason" to "closed"))
    assertThat(client.incidents(1).items).isEmpty()
  }

  @Test
  fun `a failure with retries left makes the job wait`() {
    val job = start()

    client.failJob(job.key, JobFailure(message = "not now", retryBackoff = Duration.ofMillis(3_599_001)))

    val failed = checkNotNull(client.job(job.key))
    assertThat(failed.state).isEqualTo(JobState.ACTIVE)
    assertThat(failed.retries).isEqualTo(2)
    assertThat(failed.lastFailureMessage).isEqualTo("not now")
    assertThat(failed.retryAt).isBetween(Instant.now().plusSeconds(3000), Instant.now().plusSeconds(4200))
  }

  @Test
  fun `a completed job hands its variables to the instance`() {
    val job = start()

    client.completeJob(job.key, mapOf("result" to mapOf("ok" to true)))

    val instance = client.instance(job.processInstanceKey)
    assertThat(instance?.state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(instance?.variables).containsEntry("result", mapOf("ok" to true))
    assertThat(client.job(job.key)?.state).isEqualTo(JobState.COMPLETED)
    assertThat(client.job(1)).isNull()
  }

  @Test
  fun `a job is assigned to a user and to nobody again`() {
    val job = start()

    client.assignJob(job.key, "jane")
    assertThat(client.job(job.key)?.assignee).isEqualTo("jane")

    client.assignJob(job.key, null)
    assertThat(client.job(job.key)?.assignee.orEmpty()).isEmpty()
  }

  @Test
  fun `jobs are found by every filter, page by page`() {
    val process = TestModel.bpmn("service-task")
    client.deployProcess(process.content)
    val jobs = (1..3).map { jobOf(client.startInstance(process.id).key) }
    client.assignJob(jobs[1].key, "jane")
    client.completeJob(jobs[2].key)

    fun find(filter: JobFilter) = client.jobs(filter).items.map { it.key }

    assertThat(find(JobFilter(type = process.id))).isEqualTo(jobs.map { it.key }.sorted())
    assertThat(find(JobFilter(type = process.id, assignee = "jane"))).containsExactly(jobs[1].key)
    assertThat(find(JobFilter(type = process.id, state = JobState.COMPLETED))).containsExactly(jobs[2].key)
    assertThat(client.jobs(JobFilter(type = process.id), size = 2).last).isFalse()
    assertThat(everyPage { client.jobs(JobFilter(type = process.id), it, size = 1) }.map { it.key }.toList()).isEqualTo(jobs.map { it.key }.sorted())
  }

  @Test
  fun `a message starts an instance or reaches one that waits`() {
    val starting = TestModel.bpmn("started-by-message")
    val waiting = TestModel.bpmn("waits-for-message")
    client.deployProcess(starting.content)
    client.deployProcess(waiting.content)
    val instance = client.startInstance(waiting.id, mapOf("order" to waiting.id)).key

    val started = client.publishMessage(starting.id, variables = mapOf("a" to 1))
    val correlated = client.publishMessage(waiting.id, correlationKey = waiting.id, variables = mapOf("paid" to true))

    assertThat(started.outcome).isEqualTo(MessageOutcome.STARTED)
    assertThat(client.instance(checkNotNull(started.processInstanceKey))?.variables).containsEntry("a", 1)
    assertThat(correlated.outcome).isEqualTo(MessageOutcome.CORRELATED)
    assertThat(correlated.processInstanceKey).isEqualTo(instance)
    assertThat(client.instance(instance)?.state).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  /** Starts an instance that waits at its service task, with the variables `a` and `b`. */
  private fun start(): JobRef {
    val process = TestModel.bpmn("service-task")
    client.deployProcess(process.content)
    return jobOf(client.startInstance(process.id, mapOf("a" to 1, "b" to "x")).key)
  }

  private fun jobOf(processInstanceKey: Long) = client.jobs(JobFilter(processInstanceKey = processInstanceKey)).items.single()
}
