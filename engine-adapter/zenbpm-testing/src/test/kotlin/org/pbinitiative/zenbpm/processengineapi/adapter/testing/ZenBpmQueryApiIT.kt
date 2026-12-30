/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.function.Predicate

/** What a test finds without waiting. */
internal class ZenBpmQueryApiIT {

  @Test
  fun `the user tasks are those of the instances the test started, and not those of others`() {
    processTest {
      val process = deployed("user-task")
      val ofSomebodyElse = SharedEngine.client.startInstance(process.id).key
      val first = start(process, "clerk" to "ann")
      val second = start(process, "clerk" to "ben")
      eventually { userTasks().size == 2 }

      assertThat(userTasks().map { it.instance }).containsExactlyInAnyOrder(first, second)
      assertThat(userTasks("task")).hasSize(2)
      assertThat(userTasks("other")).isEmpty()
      assertThat(userTasks("task") { it.meta["assignee"] == "ben" }.single().instance).isEqualTo(second)
      // One that is named is looked into whoever started it.
      assertThat(userTasks(null, CommonRestrictions.PROCESS_INSTANCE_ID to "$ofSomebodyElse")).hasSize(1)
      SharedEngine.requests.cancel(ofSomebodyElse)
    }
  }

  @Test
  fun `a handler gets the tasks of others as well, of the process its subscription is restricted to`() {
    val (process, another) = List(2) { TestModel.bpmn("user-task").also { SharedEngine.client.deployProcess(it.content) } }
    val (ofSomebodyElse, ofAnother) = listOf(process, another).map { SharedEngine.client.startInstance(it.id).key }
    processTest("zenbpm.user-task-job-types" to "${process.id},${another.id}") {
      val handled = LinkedBlockingQueue<TaskInformation>()
      subscribe(TaskType.USER, "task", mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to process.id)) { task, _ -> handled += task }

      assertThat(userTasks()).isEmpty()

      assertThat(handled.map { it.instance }).containsExactly("$ofSomebodyElse")
    }
    listOf(ofSomebodyElse, ofAnother).forEach(SharedEngine.requests::cancel)
  }

  @Test
  fun `a task is found by the restrictions its meta fits, and tenants exclude nothing`() {
    processTest {
      val instance = start("user-task", "clerk" to "ann")
      start("user-task", "clerk" to "ann")
      eventually { userTasks().size == 2 }
      val task = userTasks(null, CommonRestrictions.PROCESS_INSTANCE_ID to instance).single()

      listOf(CommonRestrictions.PROCESS_DEFINITION_ID, CommonRestrictions.PROCESS_DEFINITION_KEY, CommonRestrictions.ACTIVITY_INSTANCE_ID, CommonRestrictions.EXECUTION_ID).forEach {
        assertThat(userTasks(null, it to task.meta.getValue(it)).map(TaskInformation::taskId)).describedAs(it).containsExactly(task.taskId)
        assertThat(userTasks(null, it to "0")).describedAs(it).isEmpty()
      }
      assertThat(userTasks(null, CommonRestrictions.ACTIVITY_ID to "task", CommonRestrictions.TENANT_ID to "nobody")).hasSize(2)
      assertThat(userTasks(null, CommonRestrictions.BUSINESS_KEY to "none")).isEmpty()
      assertThat(userTasks(null, CommonRestrictions.PROCESS_INSTANCE_ID to "no-number")).isEmpty()
    }
  }

  @Test
  fun `a restriction that means nothing to a query is refused`() {
    processTest {
      assertThatThrownBy { userTasks(null, CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "5") }.hasMessageContaining("workerLockDuration")
      assertThatThrownBy { externalTasks(null, "colour" to "blue") }.hasMessageContaining("colour")
    }
  }

  @Test
  fun `the external tasks are found by their job type, in a sub-process, in a called process and in all its nesting`() {
    processTest {
      val called = deployed("service-task")
      val calling = startWithChildren(called)
      val nested = deployed("nested-rows")
      val outer = start(nested, "items" to listOf("a", "b"))
      eventually { externalTasks().size == 4 }

      val inCalled = externalTasks(called.id).single()
      // A called process is an instance of its own, and a sub-process is not.
      assertThat(inCalled.instance).isNotEqualTo(calling)
      assertThat(externalTasks(null, CommonRestrictions.PROCESS_INSTANCE_ID to calling).single().instance).isEqualTo(calling)
      assertThat(externalTasks(null, CommonRestrictions.PROCESS_INSTANCE_ID to inCalled.instance!!).single().taskId).isEqualTo(inCalled.taskId)
      assertThat(externalTasks(nested.id).map { it.instance }).containsExactly(outer, outer)
      assertThat(userTasks()).isEmpty()
    }
  }

  @Test
  fun `the job of a listener at a user task is an external task`() {
    processTest {
      val process = TestModel.bpmn("user-task")
        .let { it.with("<zenbpm:taskHeaders>", "<zenbpm:executionListeners><zenbpm:executionListener eventType=\"start\" type=\"${it.id}-listener\"/></zenbpm:executionListeners><zenbpm:taskHeaders>") }
        .also(::deploy)
      start(process, "clerk" to "ann")
      eventually { externalTasks().size == 1 }

      assertThat(userTasks()).isEmpty()
      complete(externalTasks("${process.id}-listener").single())

      eventually { userTasks().size == 1 }
      assertThat(externalTasks()).isEmpty()
    }
  }

  @Test
  fun `a task that is found has the meta its handler gets`() {
    processTest {
      val handled = LinkedBlockingQueue<TaskInformation>()
      val service = deployed("service-task")
      subscribe(TaskType.EXTERNAL, service.id) { task, _ -> handled += task }
      start(service)
      val byWorker = handled.poll(30, TimeUnit.SECONDS)!!
      val found = externalTasks(service.id).single()

      // A handler of a service task has these when it asks for them.
      val ofTheElement = setOf(CommonRestrictions.ACTIVITY_INSTANCE_ID, CommonRestrictions.EXECUTION_ID)
      assertThat(found.meta - ofTheElement).isEqualTo(byWorker.meta - TaskInformation.REASON)
      assertThat(found.meta).containsKeys("topicName", "header.url", TaskInformation.RETRIES, "creationDate").containsKeys(*ofTheElement.toTypedArray())

      val user = deployed("user-task")
      processTest("zenbpm.user-task-job-types" to user.id) {
        subscribe(TaskType.USER, "task") { task, _ -> handled += task }
        start(user, "clerk" to "ann")
        eventually { userTasks().size == 1 }
        // The query looked for the handler first.
        val byHandler = handled.poll(30, TimeUnit.SECONDS)!!
        assertThat(userTasks().single()).isEqualTo(TaskInformation(byHandler.taskId, byHandler.meta - TaskInformation.REASON))
      }
    }
  }

  @Test
  fun `what is known of an instance is told, whoever started it, and nothing of one that is not there`() {
    processTest {
      val process = deployed("service-task")
      val instance = "${SharedEngine.client.startInstance(process.id, businessKey = "order-1").key}"

      val information = query().getProcessInformation(instance)!!

      assertThat(information.instanceId).isEqualTo(instance)
      assertThat(information.meta).containsEntry(CommonRestrictions.PROCESS_DEFINITION_KEY, process.id).containsEntry(CommonRestrictions.BUSINESS_KEY, "order-1")
      assertThat(query().getProcessInformation("1")).isNull()
      assertThat(query().getProcessInformation("order-1")).isNull()
      SharedEngine.requests.cancel(instance.toLong())
    }
  }

  private fun ProcessTestContext.userTasks(key: String? = null, vararg restrictions: Pair<String, String>, predicate: Predicate<TaskInformation>? = null) =
    query().findUserTasks(key, mapOf(*restrictions), predicate)

  private fun ProcessTestContext.externalTasks(key: String? = null, vararg restrictions: Pair<String, String>) = query().findExternalTasks(key, mapOf(*restrictions), null)
}
