/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ServiceTaskDeliveryIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `a handler receives a task with the whole payload, with a named part of it, and with none`() = application {
    val process = deployed(TestModel.bpmn("service-task"))
    val payload = mapOf("order" to 4711, "note" to null, "lines" to listOf(mapOf("sku" to "ä")))
    val tasks = Tasks()

    listOf(null, setOf("order", "missing"), emptySet()).forEachIndexed { number, description ->
      val subscription = subscribe(process.id, tasks, payload = description)
      engine.client.startInstance(process.id, payload)
      tasks.await(number + 1)
      unsubscribe(subscription)
    }

    assertThat(tasks.all.map { it.payload }).containsExactly(payload, mapOf("order" to 4711), emptyMap())
    val meta = tasks.all.first().information.meta
    assertThat(meta).containsAllEntriesOf(
      mapOf("reason" to TaskInformation.CREATE, "activityId" to "task", "topicName" to process.id, "retries" to "3", "header.url" to "https://example.com/charge")
    )
    val job = checkNotNull(engine.client.job(tasks.all.first().taskId.toLong()))
    assertThat(tasks.all.first().information.getMetaValueAsOffsetDate("creationDate")?.toInstant()).isEqualTo(job.createdAt.truncatedTo(ChronoUnit.MILLIS))
  }

  /** Without the token and the client id the lock would stand, and the second delivery came after its five minutes. */
  @Test
  fun `a task whose handler throws is delivered again after the pause of the model, with one retry less`() = application {
    val process = deployed(TestModel.bpmn("service-task").with("retries=\"3\"", "retries=\"3\" retryBackoff=\"PT3S\""))
    val tasks = Tasks { if (it.information.meta["retries"] == "3") error("no money") }
    subscribe(process.id, tasks)
    engine.client.startInstance(process.id)

    val (first, second) = tasks.await(2).let { tasks.all }

    assertThat(Duration.between(first.at, second.at)).isBetween(Duration.ofMillis(2_500), Duration.ofSeconds(60))
    assertThat(second.taskId).isEqualTo(first.taskId)
    assertThat(second.information.meta["retries"]).isEqualTo("2")
    assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.DELETE)
    assertThat(engine.client.job(first.taskId.toLong())?.lastFailureMessage).isEqualTo("java.lang.IllegalStateException: no money")
  }

  @Test
  fun `the configured pause replaces that of the model`() = application(ServiceTaskDeliveryConfiguration(retryTimeout = Duration.ofSeconds(1))) {
    val process = deployed(TestModel.bpmn("service-task").with("retries=\"3\"", "retries=\"3\" retryBackoff=\"PT1H\""))
    val tasks = Tasks { if (it.information.meta["retries"] == "3") error("no money") }
    subscribe(process.id, tasks)
    engine.client.startInstance(process.id)

    assertThat(tasks.await(2).information.meta["retries"]).isEqualTo("2")
  }

  @Test
  fun `a job whose last attempt failed is an incident and does not come again`() = application {
    val process = deployed(TestModel.bpmn("service-task").with(" retries=\"3\"", " retries=\"2\" retryBackoff=\"PT1S\""))
    val tasks = Tasks { error("no money") }
    subscribe(process.id, tasks)
    val instance = engine.client.startInstance(process.id).key

    eventually { engine.client.incidents(instance).items.isNotEmpty() }

    assertThat(tasks.all.map { it.information.meta["retries"] }).containsExactly("2", "1")
    assertThat(engine.client.job(tasks.all.first().taskId.toLong())?.state).isEqualTo(JobState.FAILED)
  }

  @Test
  fun `after the end of the subscription no task is delivered, also none that waited for a thread`() =
    application(ServiceTaskDeliveryConfiguration(handlerThreads = 1)) {
      val process = deployed(TestModel.bpmn("service-task"))
      val other = deployed(TestModel.bpmn("service-task"))
      val release = CountDownLatch(1)
      val tasks = Tasks { release.await() }
      val subscription = subscribe(process.id, tasks)
      repeat(2) { engine.client.startInstance(process.id) }
      tasks.await()
      // Both were pushed, and one waits.
      eventually { jobs(process.id).all { (it.deliveryToken ?: 0) > 0 } }

      unsubscribe(subscription)
      release.countDown()
      engine.client.startInstance(process.id)

      // The job that waited goes back.
      eventually { jobs(process.id).any { it.lastFailureMessage != null } }
      // Whatever is still on its way arrives before the task of a type that is subscribed after it.
      val later = Tasks()
      subscribe(other.id, later)
      engine.client.startInstance(other.id)
      later.await()
      assertThat(tasks.all).hasSize(1)
      assertThat(jobs(process.id).count { (it.deliveryToken ?: 0) == 0L }).isEqualTo(1)
    }

  @Test
  fun `a task of a multi-instance element has its item and the mapped input, and no other variable of the process`() = application {
    val process = deployed(TestModel.bpmn("multi-instance"))
    val tasks = Tasks()
    subscribe(process.id, tasks)

    engine.client.startInstance(process.id, mapOf("items" to listOf("a", "b"), "customer" to "c1", "secret" to "s"))

    tasks.await(2)
    assertThat(tasks.all.map { it.payload }).containsExactlyInAnyOrder(mapOf("item" to "a", "mapped" to "c1"), mapOf("item" to "b", "mapped" to "c1"))
  }

  @Test
  fun `the engine takes the id of an element for a job type like any other, and never delivers for it`() = application {
    val process = deployed(TestModel.bpmn("service-task").with("\"task\"", "\"lonely\""))
    val byElement = Tasks()
    val byType = Tasks()
    subscribe("lonely", byElement)
    engine.client.startInstance(process.id)
    eventually { jobs(process.id).isNotEmpty() }
    Thread.sleep(2_000)
    assertThat(jobs(process.id).single().deliveryToken ?: 0).isZero()

    subscribe(process.id, byType)

    assertThat(byType.await().information.meta["activityId"]).isEqualTo("lonely")
    assertThat(byElement.all).isEmpty()
  }

  @Test
  fun `a task that was open when the application stopped goes to the next one at once`() {
    val process = deployed(TestModel.bpmn("service-task"))
    val before = Tasks()
    val after = Tasks()
    val stopped = ApplicationUnderTest(engine).start()
    stopped.subscribe(process.id, before)
    engine.client.startInstance(process.id)
    val task = before.await()
    stopped.close()

    application {
      subscribe(process.id, after)
      assertThat(after.await().taskId).isEqualTo(task.taskId)
      // Not failed, which would have cost a retry.
      assertThat(after.await().information.meta["retries"]).isEqualTo("3")
    }
  }

  private fun application(configuration: ServiceTaskDeliveryConfiguration = ServiceTaskDeliveryConfiguration(), test: ApplicationUnderTest.() -> Unit) =
    ApplicationUnderTest(engine, configuration).use { it.start().test() }

  private fun deployed(model: TestModel) = model.also { engine.client.deployProcess(it.content) }

  private fun jobs(jobType: String): List<JobRef> = engine.client.jobs(JobFilter(type = jobType)).items
}
