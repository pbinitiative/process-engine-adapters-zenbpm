/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import kotlin.reflect.KClass

/** The classes of failure, each from an answer of the pinned engine. The lost lock needs a delivery over the job stream. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ZenBpmErrorsIT {

  private val engine = ZenBpmEngineContainer.shared()
  private val client = ZenBpmRestClient(ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, "errors-it"))

  @AfterAll
  fun close() = client.close()

  @Test
  fun `a job whose instance was cancelled is gone, for its completion and its failure`() {
    val job = start()
    EngineRequests(engine.restAddress).cancel(job.processInstanceKey)

    assertFails(ZenBpmException.Gone::class, 409) { client.completeJob(job.key) }
    assertFails(ZenBpmException.Gone::class, 409) { client.failJob(job.key, JobFailure()) }
  }

  @Test
  fun `a completed job is completed again, and is gone for a failure`() {
    val job = start()
    client.completeJob(job.key, mapOf("result" to 1))

    client.completeJob(job.key, mapOf("result" to 2))

    assertThat(client.instance(job.processInstanceKey)?.variables).containsEntry("result", 1)
    assertFails(ZenBpmException.Gone::class, 409) { client.failJob(job.key, JobFailure()) }
  }

  @Test
  fun `the engine lets an ended job be assigned`() {
    val job = start()
    client.completeJob(job.key)

    client.assignJob(job.key, "jane")

    assertThat(client.job(job.key)?.state).isEqualTo(JobState.COMPLETED)
  }

  @Test
  fun `a job the engine does not know is gone`() {
    assertFails(ZenBpmException.Gone::class, 404) { client.completeJob(1) }
    assertFails(ZenBpmException.Gone::class, 404) { client.failJob(1, JobFailure()) }
    assertFails(ZenBpmException.Gone::class, 404) { client.assignJob(1, "jane") }
  }

  @Test
  fun `nothing waits for a message`() {
    assertFails(ZenBpmException.NotWaiting::class, 404) { client.publishMessage("nobody-waits-for-this") }
    assertFails(ZenBpmException.NotWaiting::class, 404) { client.publishMessage("nobody-waits-for-this", "key") }
  }

  @Test
  fun `a start the engine refuses`() {
    val process = TestModel.bpmn("service-task")
    val definition = client.deployProcess(process.content).key

    assertFails(ZenBpmException.Permanent::class, 404) { client.startInstance("${process.id}-unknown") }
    assertFails(ZenBpmException.Permanent::class, 404) { client.startInstance(1) }
    assertFails(ZenBpmException.Permanent::class, 404) { client.startInstanceAt(1, listOf("task")) }
    assertFails(ZenBpmException.Permanent::class, 500) { client.startInstanceAt(definition, listOf("unknown")) }
  }

  @Test
  fun `files and decisions the engine refuses`() {
    assertFails(ZenBpmException.Permanent::class, 400) { client.deployProcess("no bpmn".encodeToByteArray()) }
    assertFails(ZenBpmException.Permanent::class, 400) { client.deployDecisions("no dmn".encodeToByteArray()) }
    assertFails(ZenBpmException.Permanent::class, 404) { client.evaluateDecision("unknown") }
  }

  @Test
  fun `the variables of an instance that has ended, or that the engine does not know`() {
    val job = start()
    client.setVariables(job.processInstanceKey, mapOf("a" to 1))
    client.completeJob(job.key)

    assertFails(ZenBpmException.Permanent::class, 409) { client.setVariables(job.processInstanceKey, mapOf("a" to 2)) }
    assertFails(ZenBpmException.Permanent::class, 409) { client.deleteVariable(job.processInstanceKey, "a") }
    assertFails(ZenBpmException.Permanent::class, 404) { client.setVariables(1, mapOf("a" to 2)) }
    assertThat(client.deleteVariable(1, "a")).isFalse()
  }

  private fun assertFails(expected: KClass<out ZenBpmException>, status: Int, call: () -> Unit) {
    val failure = runCatching(call).exceptionOrNull()

    assertThat(failure).isInstanceOf(expected.java)
    assertThat((failure as ZenBpmException).status).isEqualTo(status)
    // The engine says why, behind the status.
    assertThat(failure.message).matches(".*was answered with $status \\S+.*")
  }

  private fun start(): JobRef {
    val process = TestModel.bpmn("service-task")
    client.deployProcess(process.content)
    return client.jobs(JobFilter(processInstanceKey = client.startInstance(process.id).key)).items.single()
  }
}
