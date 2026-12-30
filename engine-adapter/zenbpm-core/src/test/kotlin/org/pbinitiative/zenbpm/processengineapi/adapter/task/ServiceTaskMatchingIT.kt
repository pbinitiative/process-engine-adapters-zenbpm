/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.everyPage
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ServiceTaskMatchingIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `two subscriptions for one job type, restricted to different processes, get their own tasks only`() = application {
    val first = deployed(TestModel.bpmn("service-task"))
    val second = deployed(TestModel.bpmn("service-task").let { it.with("type=\"${it.id}\"", "type=\"${first.id}\"") })
    val (ofFirst, ofSecond) = Tasks() to Tasks()
    subscribe(first.id, ofFirst, mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to first.id))
    subscribe(first.id, ofSecond, mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to second.id))

    val started = (1..5).map { engine.client.startInstance(first.id).key to engine.client.startInstance(second.id).key }

    eventually { ofFirst.all.size + ofSecond.all.size == 10 }
    assertThat(ofFirst.all.map { it.instance }).containsExactlyInAnyOrderElementsOf(started.map { "${it.first}" })
    assertThat(ofSecond.all.map { it.instance }).containsExactlyInAnyOrderElementsOf(started.map { "${it.second}" })
  }

  @Test
  fun `each restriction selects its task, and what it names is in the meta`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val other = engine.client.startInstance(process.id, businessKey = "${process.id}/other").key
    val instance = engine.client.startInstance(process.id, businessKey = "${process.id}/1")
    val latest = engine.client.deployProcess(process.with("Waits at a service task", "Still waits").content).key
    val ofLatest = engine.client.startInstance(process.id).key
    val job = jobs(process.id).single { it.processInstanceKey == instance.key }

    // An application each. When one stops, the engine offers the task to the next.
    mapOf(
      CommonRestrictions.PROCESS_INSTANCE_ID to "${instance.key}",
      CommonRestrictions.BUSINESS_KEY to "${process.id}/1",
      CommonRestrictions.ACTIVITY_INSTANCE_ID to "${job.elementInstanceKey}",
      CommonRestrictions.EXECUTION_ID to "${job.elementInstanceKey}",
    ).forEach { (restriction, value) ->
      ApplicationUnderTest(engine).use {
        val tasks = Tasks()
        it.start().subscribe(process.id, tasks, mapOf(restriction to value))
        assertThat(tasks.await().instance).describedAs(restriction).isEqualTo("${instance.key}")
        assertThat(tasks.await().information.meta).containsEntry(restriction, value)
        eventually { jobs(process.id).filter { job -> job.processInstanceKey != instance.key }.all { job -> (job.attempts ?: 0) > 0 } }
        assertThat(tasks.all).hasSize(1)
      }
    }

    val tasks = Tasks()
    subscribe(process.id, tasks, mapOf(CommonRestrictions.PROCESS_DEFINITION_ID to "$latest"))
    assertThat(tasks.await().instance).isEqualTo("$ofLatest").isNotEqualTo("$other")
    assertThat(tasks.await().information.meta).containsEntry(CommonRestrictions.PROCESS_DEFINITION_ID, "$latest").containsEntry(CommonRestrictions.PROCESS_DEFINITION_KEY, process.id)
      .doesNotContainKeys(CommonRestrictions.ACTIVITY_INSTANCE_ID, CommonRestrictions.EXECUTION_ID, CommonRestrictions.BUSINESS_KEY, CommonRestrictions.TENANT_ID)
  }

  @Test
  fun `a subscription restricted to a tenant receives a task like any other`() = application {
    listOf(mapOf(CommonRestrictions.TENANT_ID to "a"), mapOf(CommonRestrictions.WITHOUT_TENANT_ID to "true")).forEach { restrictions ->
      val process = deployed(TestModel.bpmn("service-task"))
      val tasks = Tasks()
      subscribe(process.id, tasks, restrictions)

      engine.client.startInstance(process.id)

      assertThat(tasks.await().information.meta).doesNotContainKey(CommonRestrictions.TENANT_ID)
    }
  }

  @Test
  fun `a task nobody accepts is delivered to a subscription that is added later`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val (nobody, later) = Tasks() to Tasks()
    subscribe(process.id, nobody, mapOf(CommonRestrictions.BUSINESS_KEY to "none"))
    engine.client.startInstance(process.id)
    eventually { (jobs(process.id).single().attempts ?: 0) >= 2 }

    subscribe(process.id, later)
    val subscribed = Instant.now()

    val task = later.await()
    assertThat(Duration.between(subscribed, task.at)).isLessThan(Duration.ofMinutes(1))
    assertThat(task.information.meta["retries"]).isEqualTo("3")
    assertThat(nobody.all).isEmpty()
  }

  /** The model allows it, and the first real failure is an incident then. */
  @Test
  fun `a task without retries that nobody accepts is no incident`() = application {
    val process = deployed(TestModel.bpmn("service-task").with("retries=\"3\"", "retries=\"0\""))
    subscribe(process.id, Tasks(), mapOf(CommonRestrictions.BUSINESS_KEY to "none"))
    val instance = engine.client.startInstance(process.id).key

    eventually { (jobs(process.id).single().attempts ?: 0) >= 2 }

    assertThat(jobs(process.id).single().state).isEqualTo(JobState.ACTIVE)
    assertThat(engine.client.incidents(instance).items).isEmpty()
  }

  @Test
  fun `with two applications on one job type every task reaches the one that accepts it`() {
    val process = deployed(TestModel.bpmn("service-task"))
    ApplicationUnderTest(engine).use { left ->
      ApplicationUnderTest(engine).use { right ->
        val (ofLeft, ofRight) = Tasks() to Tasks()
        left.start().subscribe(process.id, ofLeft, mapOf(CommonRestrictions.BUSINESS_KEY to "${process.id}/left"))
        right.start().subscribe(process.id, ofRight, mapOf(CommonRestrictions.BUSINESS_KEY to "${process.id}/right"))
        val begun = Instant.now()

        // One after the other: the engine takes turns, and in turns every task would go to the right one at once.
        val (forLeft, forRight) = listOf("left", "right").map { side -> List(10) { "${engine.client.startInstance(process.id, businessKey = "${process.id}/$side").key}" } }

        eventually { ofLeft.all.size + ofRight.all.size == 20 }
        assertThat(ofLeft.all.map { it.instance }).containsExactlyInAnyOrderElementsOf(forLeft)
        assertThat(ofRight.all.map { it.instance }).containsExactlyInAnyOrderElementsOf(forRight)
        val attempts = jobs(process.id).map { it.attempts ?: 0 }
        assertThat(attempts.sum()).isPositive()
        println("MEASURED two applications: 20 tasks after ${Duration.between(begun, Instant.now()).toMillis()} ms, at most ${attempts.max()} returns, ${attempts.sum()} in all")
      }
    }
  }

  /** As long as they all come back every second, 500 jobs are 500 writes a second. */
  @Test
  fun `five hundred tasks nobody accepts come back less and less, and do not hold up a new one`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val wanted = Tasks()
    Executors.newFixedThreadPool(8).use { threads ->
      (1..500).map { threads.submit(Callable { engine.client.startInstance(process.id) }) }.forEach { it.get() }
    }
    fun returns() = jobs(process.id).sumOf { it.attempts ?: 0 }

    subscribe(process.id, wanted, mapOf(CommonRestrictions.BUSINESS_KEY to "wanted"))
    Thread.sleep(20_000)
    val first = returns()
    Thread.sleep(20_000)
    val second = returns() - first
    val started = Instant.now()
    engine.client.startInstance(process.id, businessKey = "wanted")
    val delivered = Duration.between(started, wanted.await().at)

    println("MEASURED 500 unmatched: $first returns in the first 20 s, $second in the next, a new task after ${delivered.toMillis()} ms")
    assertThat(second).isLessThan(first / 2)
    // Two seconds are what is asked for, with a second on top for a slow machine.
    assertThat(delivered).isLessThan(Duration.ofSeconds(3))
  }

  @Test
  fun `a task in a sub-process names the instance that was started, and one in a called process the called instance`() = application {
    val called = deployed(TestModel.bpmn("service-task"))
    val calling = deployed(TestModel.bpmn("has-child-processes").with("called-process", called.id))
    val (inSubProcess, inCalled) = Tasks() to Tasks()
    subscribe(calling.id, inSubProcess, mapOf(CommonRestrictions.BUSINESS_KEY to "${calling.id}/1"))
    subscribe(called.id, inCalled)

    val instance = engine.client.startInstance(calling.id, businessKey = "${calling.id}/1").key

    val task = inSubProcess.await()
    assertThat(task.instance).isEqualTo("$instance")
    assertThat(task.information.meta).containsEntry(CommonRestrictions.PROCESS_DEFINITION_KEY, calling.id)
    // The engine names another row.
    assertThat(jobs(calling.id).single().processInstanceKey).isNotEqualTo(instance)
    val calledInstance = jobs(called.id).single().processInstanceKey
    assertThat(calledInstance).isNotEqualTo(instance)
    assertThat(inCalled.await().instance).isEqualTo("$calledInstance")
    assertThat(inCalled.await().information.meta).containsEntry(CommonRestrictions.PROCESS_DEFINITION_KEY, called.id)
  }

  @Test
  fun `the tasks of a multi-instance element name the instance that was started`() = application {
    val process = deployed(TestModel.bpmn("multi-instance"))
    val tasks = Tasks()
    subscribe(process.id, tasks, mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to process.id))

    val instance = engine.client.startInstance(process.id, mapOf("items" to listOf("a", "b"), "customer" to "c1")).key

    tasks.await(2)
    assertThat(tasks.all.map { it.instance }).containsOnly("$instance")
    assertThat(jobs(process.id).map { it.processInstanceKey }).doesNotContain(instance)
  }

  /** The engine counts a return as a failure when it looks up the next pause of the model. */
  @Test
  fun `a job that was handed back twice waits after its first failure as if that was the third`() = application {
    val process = deployed(TestModel.bpmn("service-task").with("retries=\"3\"", "retries=\"3\" retryBackoff=\"PT1S,PT1S,PT1H\""))
    val nobody = subscribe(process.id, Tasks(), mapOf(CommonRestrictions.BUSINESS_KEY to "none"))
    engine.client.startInstance(process.id)
    eventually { (jobs(process.id).single().attempts ?: 0) >= 2 }
    unsubscribe(nobody)
    val failing = Tasks { error("no money") }

    subscribe(process.id, failing)

    eventually { jobs(process.id).single().retries == 2 }
    val job = jobs(process.id).single()
    assertThat(failing.all.single().information.meta["retries"]).isEqualTo("3")
    assertThat(job.retryAt).isAfter(Instant.now() + Duration.ofMinutes(50))
  }

  private fun application(test: ApplicationUnderTest.() -> Unit) = ApplicationUnderTest(engine).use { it.start().test() }

  private fun deployed(model: TestModel) = model.also { engine.client.deployProcess(it.content) }

  private fun jobs(jobType: String): List<JobRef> = everyPage { engine.client.jobs(JobFilter(type = jobType), it) }.toList()
}
