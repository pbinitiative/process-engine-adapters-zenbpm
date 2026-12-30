/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.correlation

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.correlation.CorrelationApi
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.task.eventually
import java.util.concurrent.TimeUnit

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class CorrelationApiIT {

  private val engine = EngineUnderTest()
  private val api: CorrelationApi = CorrelationApiImpl(engine.commands)

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `an instance that waits at a catch event moves on and has the payload, and one with another key does not`() {
    val process = deployed("waits-for-message")
    val (one, another) = listOf("1", "2").map { waiting(process, it) }

    correlate(process, "1", mapOf("paid" to true, "note" to null))

    assertThat(instance(one).state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(instance(one).variables).isEqualTo(mapOf("order" to "1", "paid" to true, "note" to null))
    assertThat(instance(another).state).isEqualTo(ProcessInstanceState.ACTIVE)
    assertThat(instance(another).variables).isEqualTo(mapOf("order" to "2"))
  }

  /** The opposite of a completion, which hands on nothing without a mapping. */
  @Test
  fun `an output mapping at the event lets only the variables it names through`() {
    val process = deployed(
      TestModel.bpmn("waits-for-message").with(
        "<bpmn:incoming>to-wait</bpmn:incoming>",
        """<bpmn:extensionElements><zenbpm:ioMapping><zenbpm:output source="=paid" target="received"/></zenbpm:ioMapping></bpmn:extensionElements>
          <bpmn:incoming>to-wait</bpmn:incoming>""",
      )
    )
    val instance = waiting(process, "1")

    correlate(process, "1", mapOf("paid" to true, "note" to "lost"))

    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "received" to true))
  }

  @Test
  fun `a receive task takes the message and its payload`() {
    val process = deployed("receive-task")
    val instance = waiting(process, "1")

    correlate(process, "1", mapOf("paid" to true))

    assertThat(waitsAt(instance)).containsExactly("after")
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "paid" to true))
  }

  @Test
  fun `a boundary event takes the message and its payload, and ends the task it interrupts`() {
    val process = deployed("boundary-message")
    val instance = waiting(process, "1")

    correlate(process, "1", mapOf("paid" to true))

    assertThat(waitsAt(instance)).containsExactly("after")
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "paid" to true))
  }

  @Test
  fun `a boundary event that does not interrupt takes one message after the other, and the task stays open`() {
    val process = deployed(TestModel.bpmn("boundary-message").with("cancelActivity=\"true\"", "cancelActivity=\"false\""))
    val instance = waiting(process, "1")

    correlate(process, "1", mapOf("paid" to 1))
    correlate(process, "1", mapOf("paid" to 2))

    assertThat(waitsAt(instance)).containsExactlyInAnyOrder("task", "after", "after")
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "paid" to 2))
  }

  /** The sub-process is a row of its own, which begins to wait a moment after the start was answered. */
  @Test
  fun `an event in a sub-process takes the message, whose payload stays there unless it is mapped`() {
    val process = deployed("message-in-sub-process")
    val instance = waiting(process, "1")
    val subProcess = waitingChild(instance)

    correlate(process, "1", mapOf("paid" to true))

    eventually { instance(instance).state == ProcessInstanceState.COMPLETED }
    assertThat(instance(subProcess).variables).containsEntry("paid", true)
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1"))
  }

  @Test
  fun `a tenant changes nothing`() {
    val process = deployed("waits-for-message")
    val instance = waiting(process, "1")
    val restrictions = mapOf(CommonRestrictions.TENANT_ID to "tenant")

    api.correlateMessage(CorrelateMessageCmd(process.id, mapOf("paid" to true), Correlation.withKey("1"), restrictions)).get(1, TimeUnit.MINUTES)

    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "paid" to true))
  }

  /** What a model that was drawn for Camunda 8 can run into, since that engine takes numbers as well. */
  @Test
  fun `an instance whose key is a number or missing fails when it reaches the event, unless the model makes a string of it`() {
    val process = deployed("waits-for-message")
    val converting = deployed(TestModel.bpmn("waits-for-message").with("\"=order\"", "\"=string(order)\""))

    val failed = listOf(mapOf("order" to 42), emptyMap()).map { engine.client.startInstance(process.id, it) }
    val waiting = engine.client.startInstance(converting.id, mapOf("order" to 42))
    correlate(converting, "42")

    assertThat(failed).allSatisfy {
      assertThat(it.state).isEqualTo(ProcessInstanceState.FAILED)
      assertThat(engine.client.incidents(it.key).items).hasSize(1)
    }
    assertThat(instance(waiting.key).state).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  private fun deployed(model: String): TestModel = deployed(TestModel.bpmn(model))

  private fun deployed(model: TestModel): TestModel = model.also { engine.client.deployProcess(it.content) }

  /** An instance whose key is [order]. It has reached its event when the start is answered. */
  private fun waiting(process: TestModel, order: String): Long = engine.client.startInstance(process.id, mapOf("order" to order)).key

  private fun waitingChild(instance: Long): Long {
    val filter = InstanceFilter(parentProcessInstanceKey = instance, includeChildProcesses = true)
    var child: Long? = null
    eventually {
      child = engine.client.instances(filter).items.singleOrNull()?.key
      child?.let(::waitsAt) == listOf("wait")
    }
    return child!!
  }

  private fun correlate(process: TestModel, key: String, payload: Map<String, Any?> = emptyMap()) {
    api.correlateMessage(CorrelateMessageCmd(process.id, payload, Correlation.withKey(key))).get(1, TimeUnit.MINUTES)
  }

  private fun instance(key: Long): ProcessInstanceRef = engine.client.instance(key)!!

  private fun waitsAt(instance: Long): List<String>? = instance(instance).activeElementInstances?.map { it.elementId }
}
