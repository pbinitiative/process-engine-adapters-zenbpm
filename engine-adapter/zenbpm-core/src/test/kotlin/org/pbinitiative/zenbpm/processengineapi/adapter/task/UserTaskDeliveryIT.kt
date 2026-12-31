/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Each model has a job type of its own, so that no look sees the tasks of another test. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class UserTaskDeliveryIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `a user task is delivered once over five looks, with its assignee, its payload and what its meta says`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("clerk" to "kermit", "amount" to 7), businessKey = "order-1").key
    application(process) {
      val tasks = Tasks().also { subscribe(it, "task") }

      look(5)

      val task = tasks.all.single()
      val job = engine.client.jobs(JobFilter(process.id)).items.single()
      assertThat(task.payload).isEqualTo(mapOf("clerk" to "kermit", "amount" to 7, "tenfold" to 70))
      assertThat(task.taskId).isEqualTo("${job.key}")
      assertThat(task.information.meta).isEqualTo(
        mapOf(
          "reason" to "create", "assignee" to "kermit", "header.form" to "approval", "creationDate" to "${job.createdAt}",
          "processInstanceId" to "$instance", "processDefinitionKey" to process.id, "processDefinitionId" to "${engine.client.instance(instance)?.processDefinitionKey}",
          "businessKey" to "order-1", "activityId" to "task", "activityInstanceId" to "${job.elementInstanceKey}", "executionId" to "${job.elementInstanceKey}",
        )
      )
      assertThat(task.information.getMetaValueAsOffsetDate("creationDate")).isBefore(OffsetDateTime.now().plusMinutes(5))
      assertThat(repository.getActiveSubscriptionForTask(task.taskId)).isNotNull
    }
  }

  @Test
  fun `a user task of the type the engine gives it by default is delivered without any configuration`() {
    val process = deployed(TestModel.bpmn("user-task").let { it.with("<zenbpm:taskDefinition type=\"${it.id}\"/>", "") })
    val instance = engine.client.startInstance(process.id).key
    val repository = ConcurrentSubscriptionRepository()
    PullUserTaskDelivery(engine.commands.calls, repository, OpenUserTasks(repository)).use { delivery ->
      val tasks = Tasks()
      ZenBpmTaskSubscriptionApiImpl(repository).subscribeForTask(userTasks(tasks, mapOf(CommonRestrictions.PROCESS_INSTANCE_ID to "$instance"))).get()

      delivery.refresh()

      assertThat(tasks.all.single().instance).isEqualTo("$instance")
    }
  }

  @Test
  fun `a user task with a job type of its own is delivered only where that type is configured`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id)
    val (with, without) = Tasks() to Tasks()

    application(process) { subscribe(with); look() }
    UserTaskApplication(engine.commands, "${process.id}-other").use { it.subscribe(without); it.look() }

    assertThat(with.all).hasSize(1)
    assertThat(without.all).isEmpty()
  }

  @Test
  fun `a task whose model names no assignee, or whose expression gives none, has none in its meta`() {
    val nameless = deployed(TestModel.bpmn("user-task").with("<zenbpm:assignmentDefinition assignee=\"=clerk\"/>", ""))
    val empty = deployed("user-task")

    // The engine says it in two ways.
    assertThat(listOf(nameless, empty).map { engine.client.startInstance(it.id); engine.client.jobs(JobFilter(it.id)).items.single().assignee }).containsExactly("", null)
    listOf(nameless, empty).forEach { process ->
      application(process) {
        val tasks = Tasks().also { subscribe(it) }
        look(2)
        assertThat(tasks.all.single().information.meta).doesNotContainKey("assignee")
      }
    }
  }

  @Test
  fun `an assignment made at the engine is told at the next look, and so is its end`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id, mapOf("clerk" to "kermit"))
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      engine.client.assignJob(tasks.all.single().taskId.toLong(), "piggy")
      look(2)
      engine.client.assignJob(tasks.all.first().taskId.toLong(), null)
      look(2)

      assertThat(tasks.reasons).containsExactly("create", "assign", "assign")
      assertThat(tasks.all.map { it.assignee }).containsExactly("kermit", "piggy", null)
    }
  }

  @Test
  fun `a subscription gets the tasks of its element, and each restriction selects its task`() {
    val process = deployed("user-task")
    val (first, second) = List(2) { engine.client.startInstance(process.id, businessKey = "order-$it") }
    val job = engine.client.jobs(JobFilter(processInstanceKey = first.key)).items.single()
    val definition = "${first.processDefinitionKey}"
    mapOf(
      "processInstanceId" to "${first.key}", "businessKey" to "order-0", "activityInstanceId" to "${job.elementInstanceKey}", "executionId" to "${job.elementInstanceKey}",
    ).forEach { (key, value) ->
      application(process) {
        val (selected, others) = Tasks() to Tasks()
        subscribe(selected, restrictions = mapOf(key to value, "processDefinitionId" to definition, "processDefinitionKey" to process.id, "activityId" to "task", "tenantId" to "none"))
        subscribe(others, "task")
        look()
        assertThat(selected.all.map { it.instance }).describedAs(key).containsExactly("${first.key}")
        assertThat(others.all.map { it.instance }).describedAs(key).containsExactly("${second.key}")
      }
    }
    application(process) {
      val nothing = Tasks()
      subscribe(nothing, "another-element")
      subscribe(nothing, restrictions = mapOf("activityId" to "another-element"))
      subscribe(nothing, restrictions = mapOf("processDefinitionKey" to "another-process"))
      look()
      assertThat(nothing.all).isEmpty()
    }
  }

  @Test
  fun `an open task is delivered to a subscription that takes the place of an ended one, also to an equal one`() {
    val process = deployed("user-task")
    engine.client.startInstance(process.id)
    application(process) {
      val tasks = Tasks()
      val before = subscribe(tasks)
      look()

      unsubscribe(before)
      assertThat(subscribe(tasks)).isEqualTo(before)
      look(2)

      assertThat(tasks.reasons).containsExactly("create", "create")
    }
  }

  @Test
  fun `each task of a multi-instance element has its own item, also where the process has a variable of that name`() {
    val process = deployed("user-task-per-item")
    engine.client.startInstance(process.id, mapOf("items" to listOf("a", "b", "c"), "item" to "of the process", "customer" to "x"))
    engine.awaitJobs(process, 3)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }

      look()

      assertThat(tasks.all.map { it.payload["item"] }).containsExactlyInAnyOrder("a", "b", "c")
      // The other variables of the process are there as well, which the job itself does not have.
      assertThat(tasks.all).allSatisfy { assertThat(it.payload).containsEntry("mapped", "x").containsEntry("customer", "x").containsKey("items") }
    }
  }

  @Test
  fun `a task in a sub-process and one of a multi-instance element name the instance that was started`() {
    listOf("user-task-per-item" to ProcessType.MULTI_INSTANCE, "user-task-in-sub-process" to ProcessType.SUBPROCESS).forEach { (model, type) ->
      val process = deployed(model)
      val instance = engine.client.startInstance(process.id, mapOf("items" to listOf(1))).key
      engine.awaitJobs(process)
      application(process) {
        val tasks = Tasks().also { subscribe(it, restrictions = mapOf("processInstanceId" to "$instance")) }
        look()
        assertThat(tasks.all.single().instance).isEqualTo("$instance")
        val row = engine.client.instances(InstanceFilter(parentProcessInstanceKey = instance, includeChildProcesses = true)).items.single()
        assertThat(row.processType).isEqualTo(type)
      }
    }
  }

  @Test
  fun `the payload has the current value of a variable, and an input mapping with a name of its own`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("amount" to 7, "note" to "old", "gone" to 1)).key
    engine.client.setVariables(instance, mapOf("amount" to 8, "note" to null))
    application(process) {
      val (all, some, none) = List(3) { Tasks() }
      // The second and the third get the task after the one before them is gone.
      listOf(all to null, some to setOf("note", "tenfold"), none to emptySet()).forEach { (tasks, payload) ->
        val subscription = subscribe(tasks, payload = payload)
        look()
        unsubscribe(subscription)
      }

      assertThat(all.all.single().payload).isEqualTo(mapOf("amount" to 8, "note" to null, "gone" to 1, "tenfold" to 70))
      assertThat(some.all.single().payload).isEqualTo(mapOf("note" to null, "tenfold" to 70))
      assertThat(none.all.single().payload).isEmpty()
    }
  }

  @Test
  fun `a variable that is changed elsewhere is not told`() {
    val process = deployed("user-task")
    val instance = engine.client.startInstance(process.id, mapOf("amount" to 7)).key
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      look()

      engine.client.setVariables(instance, mapOf("amount" to 8))
      look(3)

      assertThat(tasks.reasons).containsExactly("create")
    }
  }

  @Test
  fun `a handler that throws keeps no other task away, and gets its task again`() {
    val process = deployed("user-task")
    val (first, second) = List(2) { "${engine.client.startInstance(process.id).key}" }
    application(process) {
      var broken = true
      val tasks = Tasks { if (broken && it.instance == first) throw AssertionError("not yet") }.also { subscribe(it) }

      look()
      broken = false
      look(3)

      assertThat(tasks.all.map { it.instance to it.information.reason }).containsExactly(first to "create", second to "create", first to "create")
    }
  }

  @Test
  fun `the job of a listener on a user task is not delivered, and the task is when the listener is done`() {
    val process = deployed(TestModel.bpmn("user-task").let {
      it.with("<zenbpm:taskHeaders>", "<zenbpm:executionListeners><zenbpm:executionListener eventType=\"start\" type=\"${it.id}\"/></zenbpm:executionListeners><zenbpm:taskHeaders>")
    })
    engine.client.startInstance(process.id)
    val ofListener = engine.client.jobs(JobFilter(process.id)).items.single()
    assertThat(ofListener.elementType).isEqualTo("USER_TASK")
    application(process) {
      val tasks = Tasks().also { subscribe(it) }

      look()
      assertThat(tasks.all).isEmpty()
      engine.client.completeJob(ofListener.key)
      look()

      assertThat(tasks.all.single().taskId).isNotEqualTo("${ofListener.key}")
    }
  }

  @Test
  fun `three hundred tasks are delivered in one look, each once`() {
    val process = deployed("user-task")
    val instances = Executors.newVirtualThreadPerTaskExecutor().use { threads ->
      threads.invokeAll(List(300) { Callable { engine.client.startInstance(process.id).key } }).map { "${it.get()}" }
    }
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      val begun = Instant.now()

      look()

      println("MEASURED 300 user tasks were delivered in one look of ${Duration.between(begun, Instant.now()).toMillis()} ms")
      assertThat(tasks.all.map { it.instance }).containsExactlyInAnyOrderElementsOf(instances)
      look()
      assertThat(tasks.all).hasSize(300)
    }
  }

  @Test
  fun `tasks whose variables are too many for one page are delivered all the same, and their ends are told`() {
    val process = deployed("user-task")
    val instances = List(100) { engine.client.startInstance(process.id, mapOf("text" to "x".repeat(45_000))).key }
    val active = JobFilter(process.id, state = JobState.ACTIVE)
    assertThatThrownBy { engine.client.jobs(active) }.isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(500) }
    assertThat(engine.client.jobs(active, size = 50).items).hasSize(50)
    application(process) {
      val tasks = Tasks().also { subscribe(it) }

      look()
      assertThat(tasks.all.map { it.instance }).containsExactlyInAnyOrderElementsOf(instances.map { "$it" })
      engine.requests.cancel(instances[70])
      look()

      assertThat(tasks.ended.single().meta["processInstanceId"]).isEqualTo("${instances[70]}")
    }
  }

  @Test
  fun `a task that is too large even alone is named, and the others are delivered`() {
    val process = deployed(TestModel.bpmn("user-task").with("source=\"=amount * 10\"", "source=\"=amount\""))
    val instances = listOf("a", "x".repeat(2_500_000), "b").map { engine.client.startInstance(process.id, mapOf("amount" to it)).key }
    application(process) {
      val tasks = Tasks().also { subscribe(it) }

      val log = logged { look() }

      assertThat(tasks.all.map { it.instance }).containsExactly("${instances[0]}", "${instances[2]}")
      assertThat(log).contains("ZENBPM-151", "'${process.id}' 2")
    }
  }

  @Test
  fun `more tasks in a row that are too large than the smallest page has keep no other task away`() {
    val process = deployed(TestModel.bpmn("user-task").with("source=\"=amount * 10\"", "source=\"=amount\""))
    val instances = (List(6) { "x".repeat(2_500_000) } + "a").map { engine.client.startInstance(process.id, mapOf("amount" to it)).key }
    application(process) {
      val tasks = Tasks().also { subscribe(it) }

      val log = logged { look() }

      assertThat(tasks.all.map { it.instance }).containsExactly("${instances.last()}")
      assertThat(log).contains("ZENBPM-151").doesNotContain("ZENBPM-140")
    }
  }

  @Test
  fun `a task with a variable that cannot be read keeps no other task away, and can be completed`() {
    val process = deployed("user-task")
    application(process) {
      val tasks = Tasks().also { subscribe(it) }
      assertThat(engine.requests.post("/v1/process-instances", """{"bpmnProcessId": "${process.id}", "variables": {"amount": 1, "deep": ${TOO_DEEP}}}""").statusCode()).isEqualTo(201)
      val readable = engine.client.startInstance(process.id, mapOf("amount" to 2)).key

      val log = logged { look() }

      assertThat(tasks.all.map { it.instance }).containsExactly("$readable")
      assertThat(log).contains("ZENBPM-137", "The variables cannot be read").doesNotContain("ZENBPM-140")
      val other = engine.client.jobs(JobFilter(process.id)).items.single { it.processInstanceKey != readable }
      completion.completeTask(CompleteTaskCmd("${other.key}")).get()
      assertThat(engine.client.job(other.key)?.state).isEqualTo(JobState.COMPLETED)
    }
  }

  private fun application(process: TestModel, test: UserTaskApplication.() -> Unit) = UserTaskApplication(engine.commands, process.id).use(test)

  private fun deployed(name: String) = deployed(TestModel.bpmn(name))

  private fun deployed(model: TestModel) = model.also { engine.client.deployProcess(it.content) }
}
