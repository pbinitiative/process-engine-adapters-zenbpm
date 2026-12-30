/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestAssertApi
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import org.assertj.core.api.AbstractThrowableAssert
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeout
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.util.concurrent.CompletableFuture

/** Each assertion where it holds and where it fails, with what a person reads then. */
internal class ZenBpmAssertApiIT {

  // Selecting a task

  @Test
  fun `one task that fits is selected, and it may come late`() {
    processTest {
      val instance = start("waits-for-message", "order" to "o").also { eventually { SharedEngine.client.instance(it.toLong())!!.activeElementInstances!!.isNotEmpty() } }
      val process = deployed("user-task")
      val late = CompletableFuture.supplyAsync {
        Thread.sleep(500)
        start(process, "clerk" to "ann")
      }

      val task = assertions().userTaskIsSelected("task", emptyMap(), null)

      assertThat(task.instance).isEqualTo(late.get()).isNotEqualTo(instance)
      assertThat(assertions().processWaitsInUserTask(late.get(), "task", emptyMap()) { it.meta["assignee"] == "ann" }).isEqualTo(task)
    }
  }

  @Test
  fun `no task that fits fails the selection, and the text names the others and where the instances stand`() {
    processTest(SOON) {
      assertFails { userTaskIsSelected("task", emptyMap(), null) }.hasMessage("There is no user task of the element 'task'. The test has started no process instance. That was so for PT0.5S.")

      val process = deployed("user-task")
      val instance = start(process, "clerk" to "ann")
      val task = assertions().userTaskIsSelected(null, emptyMap(), null)
      assertFails { userTaskIsSelected("approve", mapOf(CommonRestrictions.TENANT_ID to "t")) { true } }.hasMessage(
        "There is no user task of the element 'approve' with {tenantId=t} that the predicate accepts. Others are there: ${task.taskId} at 'task' of the instance $instance. " +
          "The process instance $instance of '${process.id}' is active and stands at 'task'. That was so for PT0.5S."
      )
      assertFails { externalTaskIsSelected("charge", emptyMap(), null) }.hasMessageStartingWith("There is no external task of the job type 'charge'. The process instance $instance")
      assertFails { userTaskIsSelected(null, emptyMap()) { false } }.hasMessageStartingWith("There is no user task that the predicate accepts.")
    }
  }

  @Test
  fun `two tasks that fit fail the selection, and are named`() {
    processTest(SOON) {
      val instance = start("user-task-per-item", "items" to listOf("a", "b"), "customer" to "c")
      eventually { query().findUserTasks(null, emptyMap(), null).size == 2 }
      val tasks = query().findUserTasks(null, emptyMap(), null)

      val failure = assertFails { userTaskIsSelected("task", emptyMap(), null) }.hasMessageStartingWith("There are 2 tasks and not one for: user task of the element 'task'.")
      tasks.forEach { failure.hasMessageContaining("${it.taskId} at 'task' of the instance $instance") }
      assertFails { processWaitsInUserTask(instance, null, emptyMap(), null) }.hasMessageStartingWith("There are 2 tasks")
      assertThat(assertions().userTaskIsSelected("task", emptyMap()) { it.taskId == tasks[0].taskId }).isEqualTo(tasks[0])
    }
  }

  @Test
  fun `a task in a called process is one of the test and not one of the instance that called it`() {
    processTest(SOON) {
      val called = deployed("user-task")
      val calling = startWithChildren(called)

      val task = assertions().userTaskIsSelected("task", emptyMap(), null)

      assertThat(task.instance).isNotEqualTo(calling)
      assertThat(assertions().processWaitsInUserTask(task.instance!!, "task", emptyMap(), null)).isEqualTo(task)
      // What the called process waits for is in the text all the same.
      assertFails { processWaitsInUserTask(calling, "task", emptyMap(), null) }.hasMessageContaining("There is no user task of the element 'task'")
        .hasMessageContaining("The process instance ${task.instance} of '${called.id}' is active and stands at 'task'.")
    }
  }

  @Test
  fun `a user task is not waited for in an instance that has ended`() {
    processTest {
      val instance = start("user-task").also { SharedEngine.requests.cancel(it.toLong()) }

      assertTimeout(Duration.ofSeconds(5)) {
        assertFails { processWaitsInUserTask(instance, "task", emptyMap(), null) }.hasMessageContaining("will be there any more").hasMessageContaining("is terminated")
      }
    }
  }

  // The handlers of the test

  @Test
  fun `a handler of user tasks is called whatever the test waits for`() {
    val process = SharedEngine.client.run { TestModel.bpmn("user-task").also { deployProcess(it.content) } }
    processTest("zenbpm.user-task-job-types" to process.id) {
      subscribe(TaskType.USER, "task") { task, _ -> runtime().userTaskCompletionApi().completeTask(CompleteTaskCmd(task.taskId, emptyMap())).get() }

      val instance = start(process, "clerk" to "ann")

      assertions().processIsFinished(instance, emptyMap())
      assertions().processHasPassedInOrder(instance, emptyMap(), "start", "task", "end")
    }
  }

  // Where an instance waits

  @Test
  fun `an instance waits at an element, also in its sub-processes, and not at one it has left or did not reach`() {
    processTest(SOON) {
      val process = deployed("nested-rows")
      val instance = start(process, "items" to listOf("a", "b"))
      listOf("outer", "each", "inner", "task").forEach { assertions().processWaitsInElement(instance, it, emptyMap()) }

      assertFails { processWaitsInElement(instance, "start", emptyMap()) }
        .hasMessage("The process does not wait at 'start'. The process instance $instance of '${process.id}' is active and stands at 'outer', 'each', 'inner', 'task'. That was so for PT0.5S.")
      assertFails { processWaitsInElement(instance, "end", emptyMap()) }
    }
  }

  @Test
  fun `an instance does not wait at the elements of a process it called`() {
    processTest(SOON) {
      val calling = startWithChildren(deployed("waits-for-timer"))
      assertions().processWaitsInElement(calling, "call", emptyMap())

      assertFails { processWaitsInElement(calling, "wait", emptyMap()) }.hasMessageContaining("stands at 'wait'")
    }
  }

  @Test
  fun `an instance does not wait at a gateway where it failed, and the text says why it failed`() {
    processTest(SOON) {
      val instance = start("no-way-out")

      assertFails { processWaitsInElement(instance, "gateway", emptyMap()) }
        .hasMessageContaining("is failed and stands at 'gateway' (failed). Incident at 'gateway': ")
      // The engine's history does not have it either.
      assertions().processHasNotPassed(instance, emptyMap(), "gateway")
    }
  }

  @Test
  fun `an instance that has ended waits nowhere, and nobody waits for it`() {
    processTest {
      val instance = start("service-task").also { SharedEngine.requests.cancel(it.toLong()) }

      assertTimeout(Duration.ofSeconds(5)) { assertFails { processWaitsInElement(instance, "task", emptyMap()) }.hasMessageContaining("and never will").hasMessageContaining("is terminated") }
    }
  }

  // What an instance passed

  @Test
  fun `an instance has passed what it entered, also in a sub-process and where it still waits`() {
    processTest(SOON) {
      val instance = start("nested-rows", "items" to listOf("a", "b"))

      assertions().processHasPassed(instance, emptyMap(), "task", "start", "inner-start")
      assertions().processHasPassedInOrder(instance, emptyMap(), "start", "outer", "outer-start", "each", "each-start", "inner", "inner-start", "task")
      assertions().processHasNotPassed(instance, emptyMap(), "end", "inner-end")

      assertFails { processHasPassed(instance, emptyMap(), "start", "inner-end", "end") }.hasMessageStartingWith("The process has not passed 'inner-end', 'end'. It passed start > outer > outer-start > each")
      assertFails { processHasNotPassed(instance, emptyMap(), "end", "task") }.hasMessageStartingWith("The process has passed 'task'. It passed start > outer")
    }
  }

  @Test
  fun `an element that was passed fails the assertion that it was not, and nobody waits for that`() {
    processTest {
      val instance = start("service-task")

      assertTimeout(Duration.ofSeconds(5)) { assertFails { processHasNotPassed(instance, emptyMap(), "task") }.hasMessage("The process has passed 'task'. It passed start > task.") }
    }
  }

  @Test
  fun `a multi-instance element was passed once for each item, and once without any`() {
    processTest(SOON) {
      val process = deployed("user-task-per-item")
      val two = start(process, "items" to listOf("a", "b"), "customer" to "c")
      assertions().processHasPassedInOrder(two, emptyMap(), "start", "task", "task")
      assertFails { processHasPassedInOrder(two, emptyMap(), "task", "task", "task") }.hasMessageContaining("It passed start > task > task.")

      val none = start(process, "items" to emptyList<String>(), "customer" to "c")
      assertions().processHasPassedInOrder(none, emptyMap(), "start", "task", "end")
      assertFails { processHasPassedInOrder(none, emptyMap(), "task", "task") }
    }
  }

  @Test
  fun `the order goes through the sub-processes, into them and out again`() {
    processTest(SOON) {
      val process = deployed("nested-rows")
      subscribe(TaskType.EXTERNAL, process.id) { task, _ -> complete(task) }
      val instance = start(process, "items" to listOf("a"))
      eventually { SharedEngine.state(instance)?.wireName == "completed" }

      assertions().processHasPassedInOrder(instance, emptyMap(), "start", "outer", "outer-start", "each", "each-start", "inner", "inner-start", "task", "inner-end", "each-end", "outer-end", "end")
      assertFails { processHasPassedInOrder(instance, emptyMap(), "end", "task") }.hasMessageContaining("'task' is missing after 'end'")
    }
  }

  @Test
  fun `the elements of a called process were not passed by the one that called it`() {
    processTest(SOON) {
      val called = deployed("two-tasks")
      val calling = startWithChildren(called)
      assertions().processHasPassed(calling, emptyMap(), "call", "sub-start")
      assertions().externalTaskIsSelected("${called.id}-charge", emptyMap(), null).let { assertThat(it.instance).isNotEqualTo(calling) }

      assertions().processHasNotPassed(calling, emptyMap(), "charge")
      assertFails { processHasPassed(calling, emptyMap(), "charge") }
    }
  }

  @Test
  fun `the order counts, and an element that comes again may be named again`() {
    processTest(SOON) {
      val instance = repeated(times = 3)

      assertions().processHasPassedInOrder(instance, emptyMap(), "start", "again", "task", "check", "again", "task", "check", "again", "task", "check", "end")
      assertions().processHasPassedInOrder(instance, emptyMap(), "task", "task", "end")

      assertFails { processHasPassedInOrder(instance, emptyMap(), "start", "end", "task") }
        .hasMessageStartingWith("The process has not passed 'start', 'end', 'task' in this order: 'task' is missing after 'start', 'end'. It passed start > again > task > check > again")
      assertFails { processHasPassedInOrder(instance, emptyMap(), "task", "task", "task", "task") }.hasMessageContaining("'task' is missing after")
      assertFails { processHasPassedInOrder(instance, emptyMap(), "nowhere", "task") }.hasMessageContaining("in this order: 'nowhere' is missing. It passed")
    }
  }

  @Test
  fun `a path is read whole and in its order, however many pages it has`() {
    processTest(SOON) {
      val instance = repeated(times = 15)
      val container = ZenBpmEngineContainer.shared()
      ZenBpmRestClient(ZenBpmClientConfiguration(container.restAddress, container.grpcAddress, "pages")).use { client ->
        val reader = InstanceReader(EngineCommands(client, ZenBpmCommandRetry(), Runnable::run).calls, historyPageSize = 4)

        val path = reader.historyOf(reader.rowsOf(client.instance(instance.toLong())!!)).filter { it.elementType != "SEQUENCE_FLOW" }.map { it.elementId }

        assertThat(path).isEqualTo(listOf("start") + List(15) { listOf("again", "task", "check") }.flatten() + "end")
      }
      // The text leaves out the middle.
      assertFails { processHasPassed(instance, emptyMap(), "nowhere") }.hasMessageContaining("check > (7 more) > task").hasMessageContaining("check > end.")
    }
  }

  @Test
  fun `an assertion that names no element is refused, since it would always hold`() {
    processTest {
      val instance = start("service-task")

      listOf<ProcessTestAssertApi.() -> Unit>({ processHasPassed(instance, emptyMap()) }, { processHasPassedInOrder(instance, emptyMap()) }, { processHasNotPassed(instance, emptyMap()) })
        .forEach { assertThatThrownBy { assertions().it() }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("names no element") }
    }
  }

  // The end

  @Test
  fun `an instance that waits or has failed is not finished, and one that was cancelled never will be`() {
    processTest(SOON) {
      val waiting = start("service-task")
      assertFails { processIsFinished(waiting, emptyMap()) }.hasMessageStartingWith("The process is not finished. The process instance $waiting of ").hasMessageContaining("is active and stands at 'task'.")
      assertFails { processIsFinished(start("no-way-out"), emptyMap()) }.hasMessageContaining("is failed").hasMessageContaining("Incident at 'gateway'")
    }
    processTest {
      val cancelled = start("service-task").also { SharedEngine.requests.cancel(it.toLong()) }
      assertTimeout(Duration.ofSeconds(5)) { assertFails { processIsFinished(cancelled, emptyMap()) }.hasMessage("The process instance $cancelled was cancelled and will never be finished.") }
    }
  }

  // Incidents

  @Test
  fun `an instance has the incidents of its sub-processes, also those that were resolved, and not those of a process it called`() {
    processTest(SOON) {
      val called = deployed("service-task")
      val calling = startWithChildren(called)
      val inCalled = assertions().externalTaskIsSelected(called.id, emptyMap(), null)
      fail(inCalled)
      assertions().processHasIncidents(inCalled.instance!!, emptyMap())
      assertFails { processHasIncidents(calling, emptyMap()) }.hasMessageStartingWith("The process has no incident. The process instance $calling").hasMessageContaining("Incident at 'task': no money")

      fail(assertions().externalTaskIsSelected(null, mapOf(CommonRestrictions.PROCESS_INSTANCE_ID to calling), null))
      assertions().processHasIncidents(calling, emptyMap())
      assertions().processHasIncidents(calling, mapOf(CommonRestrictions.ACTIVITY_ID to "task"))
      assertFails { processHasIncidents(calling, mapOf(CommonRestrictions.ACTIVITY_ID to "sub")) }.hasMessageStartingWith("The process has no incident with {activityId=sub}.")

      val row = SharedEngine.client.jobs(JobFilter(type = inCalled.meta["topicName"])).items.single().processInstanceKey
      SharedEngine.requests.resolve(SharedEngine.client.incidents(row).items.single().key)
      assertions().processHasIncidents(inCalled.instance!!, emptyMap())
    }
  }

  // Restrictions and ids

  @Test
  fun `a restriction the instance does not fit fails the assertion at once, and none is ignored`() {
    processTest {
      val process = deployed("service-task")
      val instance = start(process)
      val fitting = mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to process.id, CommonRestrictions.PROCESS_INSTANCE_ID to instance, CommonRestrictions.TENANT_ID to "nobody")
      val other = mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to "other", CommonRestrictions.BUSINESS_KEY to "order-1")
      val assertionsOnIt = listOf<ProcessTestAssertApi.(Map<String, String>) -> Unit>(
        { processWaitsInElement(instance, "task", it) }, { processHasPassed(instance, it, "start") }, { processHasPassedInOrder(instance, it, "start", "task") }, { processHasNotPassed(instance, it, "end") },
      )

      assertionsOnIt.forEach { assertions().it(fitting) }
      (assertionsOnIt + listOf({ processIsFinished(instance, it) }, { processHasIncidents(instance, it) }, { processWaitsInUserTask(instance, null, it, null) })).forEach { assertion ->
        assertTimeout(Duration.ofSeconds(5)) {
          assertFails { assertion(other) }.hasMessage(
            "The process instance $instance is not the one the assertion is restricted to: 'processDefinitionKey' is '${process.id}' and not 'other', 'businessKey' is null and not 'order-1'."
          )
        }
        assertThatThrownBy { assertions().assertion(mapOf("colour" to "blue")) }.hasMessageContaining("colour")
        assertThatThrownBy { assertions().assertion(mapOf(CommonRestrictions.PROCESS_INSTANCE_ID to "1")) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("another one, 1")
      }
      (assertionsOnIt.drop(1) + { processIsFinished(instance, it) }).forEach { assertion ->
        assertThatThrownBy { assertions().assertion(mapOf(CommonRestrictions.ACTIVITY_ID to "task")) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("activityId")
      }
    }
  }

  @Test
  fun `where an instance waits can be restricted to the element and to one of its tokens`() {
    processTest(SOON) {
      val instance = start("user-task-per-item", "items" to listOf("a", "b"), "customer" to "c")
      val tasks = query().findUserTasks(null, emptyMap(), null)

      assertThat(tasks).hasSize(2)
      assertions().processWaitsInElement(instance, "task", mapOf(CommonRestrictions.ACTIVITY_ID to "task", CommonRestrictions.PROCESS_INSTANCE_ID to instance))
      listOf(CommonRestrictions.ACTIVITY_INSTANCE_ID, CommonRestrictions.EXECUTION_ID).forEach { name ->
        tasks.forEach { assertions().processWaitsInElement(instance, "task", mapOf(name to it.meta.getValue(name))) }
        assertFails { processWaitsInElement(instance, "task", mapOf(name to "1")) }.hasMessageStartingWith("The process does not wait at 'task' with {$name=1}. The process instance $instance")
      }
      assertFails { processWaitsInElement(instance, "task", mapOf(CommonRestrictions.ACTIVITY_ID to "start")) }.hasMessageContaining("with {activityId=start}")
    }
  }

  @Test
  fun `an instance the test did not start is answered for, one that is not there is not, and what is no id is refused`() {
    processTest(SOON) {
      val instance = SharedEngine.client.startInstance(deployed("service-task").id).key

      assertions().processWaitsInElement("$instance", "task", emptyMap())
      assertFails { processIsFinished("1", emptyMap()) }.hasMessage("The engine has no process instance 1. That was so for PT0.5S.")
      assertThatThrownBy { assertions().processIsFinished("order-1", emptyMap()) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("'order-1'")
      SharedEngine.requests.cancel(instance)
    }
  }

  @Test
  fun `an event sub-process and a boundary event count from when they are triggered`() {
    processTest(SOON) {
      val process = deployed("event-sub-process")
      val instance = start(process, "order" to "o")
      assertions().processWaitsInElement(instance, "task", emptyMap())
      assertions().processHasNotPassed(instance, emptyMap(), "beside", "aside")

      runtime().correlationApi().correlateMessage(CorrelateMessageCmd(process.id, emptyMap<String, Any>(), Correlation.withKey("o"))).get()

      assertions().processHasPassedInOrder(instance, emptyMap(), "start", "message-start", "aside")
      assertions().processWaitsInElement(instance, "aside", emptyMap())
    }
  }

  private fun ProcessTestContext.repeated(times: Int): String {
    val process = deployed("repeats-task")
    var left = times
    subscribe(TaskType.EXTERNAL, process.id) { task, _ -> complete(task, "done" to (--left == 0)) }
    return start(process).also { instance -> eventually { SharedEngine.state(instance)?.wireName == "completed" } }
  }

  private fun ProcessTestContext.fail(task: TaskInformation) {
    runtime().serviceTaskCompletionApi().failTask(FailTaskCmd(task.taskId, "no money", null, 0, null)).get()
  }

  private fun ProcessTestContext.assertFails(assertion: ProcessTestAssertApi.() -> Unit): AbstractThrowableAssert<*, out Throwable> =
    assertThatThrownBy { assertions().assertion() }.isInstanceOf(AssertionError::class.java)
}
