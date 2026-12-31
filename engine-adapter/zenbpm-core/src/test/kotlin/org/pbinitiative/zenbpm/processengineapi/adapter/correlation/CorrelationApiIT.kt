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
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.task.eventually
import org.pbinitiative.zenbpm.processengineapi.adapter.waitsWithoutKey
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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

  @Test
  fun `a message nothing waits for yet is lost, and the future fails`() {
    val process = deployed("waits-for-message")

    val failure = failure(process, "1")
    val instance = waiting(process, "1")

    assertThat(failure).isInstanceOf(ZenBpmException.NotWaiting::class.java).hasMessageContaining("'${process.id}' may have had an effect all the same")
    assertThat(failure.status).isEqualTo(404)
    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.ACTIVE)
  }

  @Test
  fun `with a window the message is taken by an instance that begins to wait later`() {
    val process = deployed("waits-for-message")

    val future = patient(Duration.ofMinutes(1)).correlateMessage(CorrelateMessageCmd(process.id, mapOf("paid" to true), Correlation.withKey("1")))
    assertThatThrownBy { future.get(500, TimeUnit.MILLISECONDS) }.isInstanceOf(TimeoutException::class.java)
    val instance = waiting(process, "1")
    future.get(1, TimeUnit.MINUTES)

    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(instance(instance).variables).containsEntry("paid", true)
  }

  /** The two statuses have the same text of the adapter, because neither tells whether something happened. */
  @ParameterizedTest
  @CsvSource("call,404", "nowhere,500")
  fun `an instance that takes the message and fails at the next step fails the future, and has the payload`(way: String, status: Int) {
    val process = deployed("fails-after-message")
    val instance = waiting(process, "1")

    val failure = failure(process, "1", mapOf("way" to way))

    assertThat(failure.status).isEqualTo(status)
    assertThat(failure).hasMessageContaining("may have had an effect all the same")
    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.FAILED)
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "way" to way))
  }

  @Test
  fun `a message of more than four mebibytes is answered 500 as well, and had no effect`() {
    val process = deployed("waits-for-message")
    val instance = waiting(process, "1")

    val failure = failure(process, "1", mapOf("large" to "x".repeat(5 * 1024 * 1024)))

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java)
    assertThat(failure.status).isEqualTo(500)
    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.ACTIVE)
    correlate(process, "1")
    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  @Test
  fun `a key that matches nothing starts an instance where a process begins with the message, and a warning names it`() {
    val process = deployed("started-by-message")

    val log = logged { correlate(process, "nobody", mapOf("paid" to true)) }

    val started = engine.instances(process).single()
    assertThat(started.variables).isEqualTo(mapOf("paid" to true))
    assertThat(log).contains("WARN", "PROCESS-ENGINE-ZENBPM-133", process.id, "${started.key}").doesNotContain("nobody")
  }

  /** Nobody is told: the answer is the one an instance with that key would give. */
  @ParameterizedTest
  @ValueSource(strings = ["nobody", ""])
  fun `a key that matches nothing goes to an instance that waits without a key, and there is no warning`(key: String) {
    val process = deployed(waitsWithoutKey())
    val instance = waiting(process, "1")

    val log = logged { correlate(process, key, mapOf("paid" to true)) }

    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(instance(instance).variables).containsEntry("paid", true)
    assertThat(log).isEmpty()
  }

  /** Its model has a key, which this instance made an empty string of. For the engine that is no key at all. */
  @Test
  fun `a key that matches nothing goes to an instance whose key is an empty string`() {
    val process = deployed("waits-for-message")
    val instance = waiting(process, "")

    correlate(process, "nobody", mapOf("paid" to true))

    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.COMPLETED)
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "", "paid" to true))
  }

  /** The name and the key are right, and the event still waits. */
  @Test
  fun `an instance with an incident in another branch takes no message, and the message is lost`() {
    val process = deployed("incident-beside-message")
    val instance = waiting(process, "1")
    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.FAILED)

    val failure = failure(process, "1", mapOf("paid" to true))

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java)
    assertThat(failure.status).isEqualTo(500)
    assertThat(waitsAt(instance)).contains("wait")
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1"))
  }

  /** The incident is one of the job here, and the instance is still active. */
  @Test
  fun `an instance whose job failed for good takes a message in another branch all the same`() {
    val process = deployed(
      TestModel.bpmn("incident-beside-message").let {
        it.with("<bpmn:exclusiveGateway id=\"gateway\" name=\"Never\">", "<bpmn:serviceTask id=\"gateway\"><bpmn:extensionElements><zenbpm:taskDefinition type=\"${it.id}\"/></bpmn:extensionElements>")
          .with("</bpmn:exclusiveGateway>", "</bpmn:serviceTask>")
      }
    )
    val instance = waiting(process, "1")
    engine.client.failJob(engine.client.jobs(JobFilter(type = process.id)).items.single().key, JobFailure("broken", errorCode = "unknown"))
    assertThat(engine.client.incidents(instance).items).hasSize(1)
    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.ACTIVE)

    correlate(process, "1", mapOf("paid" to true))

    assertThat(waitsAt(instance)).doesNotContain("wait")
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "paid" to true))
  }

  /** The instance has no element of its own left and only waits for the event sub-process to end. */
  @Test
  fun `a message for an event sub-process of an instance that is through is answered without an outcome, and fails the future as unknown`() {
    val process = deployed("event-sub-process")
    val instance = waiting(process, "1")
    correlate(process, "1", mapOf("paid" to 1))
    engine.client.completeJob(engine.client.jobs(JobFilter(type = process.id)).items.single().key)

    val failure = failure(process, "1", mapOf("paid" to 2))

    assertThat(failure).isInstanceOf(ZenBpmException.OutcomeUnknown::class.java).hasMessageContaining("does not say what it did")
    assertThat(failure.status).isEqualTo(201)
    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.ACTIVE)
    assertThat(instance(instance).variables).isEqualTo(mapOf("order" to "1", "paid" to 1))
  }

  /** What the retry window can do, and why there is none unless somebody asks for it. */
  @Test
  fun `with a window every repetition leaves a failed instance where the step behind the start event fails`() {
    val process = deployed("fails-after-start")

    val future = patient(Duration.ofSeconds(2)).correlateMessage(CorrelateMessageCmd(process.id, mapOf("way" to "call"), Correlation.withKey("nobody")))
    assertThatThrownBy { future.get(1, TimeUnit.MINUTES) }.cause().isInstanceOf(ZenBpmException.NotWaiting::class.java)

    assertThat(future.exceptionNow()).hasMessageContaining("This was attempt ")
    val attempts = future.exceptionNow().message!!.substringAfter("This was attempt ").substringBefore(".").toInt()
    assertThat(attempts).isGreaterThan(1)
    assertThat(engine.instances(process).map { it.state }).hasSize(attempts).containsOnly(ProcessInstanceState.FAILED)
  }

  @Test
  fun `with a window a message that one instance has taken can start another process`() {
    val process = deployed("fails-after-message")
    val another = deployed(TestModel.bpmn("started-by-message").let { it.with("name=\"${it.id}\"/>", "name=\"${process.id}\"/>") })
    val instance = waiting(process, "1")

    val future = patient(Duration.ofMinutes(1)).correlateMessage(CorrelateMessageCmd(process.id, mapOf("way" to "call"), Correlation.withKey("1")))
    future.get(1, TimeUnit.MINUTES)

    assertThat(instance(instance).state).isEqualTo(ProcessInstanceState.FAILED)
    assertThat(engine.instances(another).single().variables).isEqualTo(mapOf("way" to "call"))
  }

  @Test
  fun `of two instances that wait for the same name and key the second one fails, and so it does without a key`() {
    val started = listOf(deployed("waits-for-message"), deployed(waitsWithoutKey())).flatMap { process ->
      List(2) { engine.client.startInstance(process.id, mapOf("order" to "1")) }
    }

    assertThat(started.map { it.state }).containsExactly(
      ProcessInstanceState.ACTIVE, ProcessInstanceState.FAILED, ProcessInstanceState.ACTIVE, ProcessInstanceState.FAILED,
    )
    assertThat(engine.client.incidents(started[1].key).items).hasSize(1)
  }

  @Test
  fun `an instance that waits without a key for a message a process begins with fails`() {
    val process = deployed("started-by-message")
    val waiting = deployed(waitsWithoutKey().let { it.with("name=\"${it.id}\"", "name=\"${process.id}\"") })

    assertThat(engine.client.startInstance(waiting.id).state).isEqualTo(ProcessInstanceState.FAILED)
  }

  private fun patient(window: Duration): CorrelationApi = CorrelationApiImpl(engine.commands, window)

  private fun failure(process: TestModel, key: String, payload: Map<String, Any?> = emptyMap()): ZenBpmException {
    val future = api.correlateMessage(CorrelateMessageCmd(process.id, payload, Correlation.withKey(key)))
    assertThatThrownBy { future.get(1, TimeUnit.MINUTES) }.cause().isInstanceOf(ZenBpmException::class.java)
    return future.exceptionNow() as ZenBpmException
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
