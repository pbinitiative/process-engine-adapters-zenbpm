/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** Tasks that stay open for longer than their lock. The locks are a few seconds long. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ServiceTaskLockIT {

  private val engine = EngineUnderTest()

  @AfterAll
  fun close() = engine.close()

  @Test
  fun `a task that is completed after three lock times is accepted, and was delivered once`() = application {
    val process = deployed()
    val tasks = Tasks()
    subscribe(process.id, tasks)
    engine.client.startInstance(process.id)
    val task = tasks.await().taskId
    // Another instance of the application waits for the type, and would get the job when its lock lapsed.
    ApplicationUnderTest(engine, configuration()).use { other ->
      val elsewhere = Tasks()
      other.start().subscribe(process.id, elsewhere)

      Thread.sleep(LOCK.multipliedBy(3).toMillis())
      completion.completeTask(CompleteTaskCmd(task)).get()

      assertThat(engine.client.job(task.toLong())?.state).isEqualTo(JobState.COMPLETED)
      assertThat(tasks.all).hasSize(1)
      assertThat(elsewhere.all).isEmpty()
      assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.COMPLETE)
    }
  }

  @Test
  fun `a task that is never completed ends after the maximum, and is delivered again`() = application(maxLockTime = Duration.ofSeconds(4)) {
    val process = deployed()
    val tasks = Tasks()
    subscribe(process.id, tasks)
    engine.client.startInstance(process.id)

    val again = tasks.await(2)

    assertThat(tasks.ended.first().reason).isEqualTo(TaskInformation.DELETE)
    assertThat(again.taskId).isEqualTo(tasks.all.first().taskId)
    // Nothing failed.
    assertThat(again.information.meta["retries"]).isEqualTo("3")
    assertThat(Duration.between(tasks.all.first().at, again.at)).isGreaterThan(Duration.ofSeconds(4))
  }

  @Test
  fun `as many handlers run as the cap allows, and the next task comes when one returns`() = application(maxActiveJobs = 2) {
    val process = deployed()
    val (first, last) = CountDownLatch(1) to CountDownLatch(1)
    val instances = (1..3).map { "${engine.client.startInstance(process.id).key}" }
    // The oldest returns, and the second keeps its slot.
    val tasks = Tasks { if (it.instance == instances[0]) first.await() else last.await() }
    subscribe(process.id, tasks)

    tasks.await(2)
    Thread.sleep(LOCK.toMillis())
    assertThat(tasks.all).hasSize(2)
    // The engine did not even hand it out.
    assertThat(jobs(process).count { (it.deliveryToken ?: 0) == 0L }).isEqualTo(1)
    first.countDown()

    tasks.await(3)
    last.countDown()
  }

  @Test
  fun `tasks that are open after their handler returned do not keep others away`() = application(maxActiveJobs = 2) {
    val process = deployed()
    val tasks = Tasks()
    subscribe(process.id, tasks)
    repeat(4) { engine.client.startInstance(process.id) }
    tasks.await(4)
    val begun = Instant.now()

    engine.client.startInstance(process.id)

    val waited = Duration.between(begun, tasks.await(5).at)
    println("MEASURED fifth task with a cap of two and four open ones: after ${waited.toMillis()} ms")
    assertThat(waited).isLessThan(LOCK)
    tasks.all.forEach { completion.completeTask(CompleteTaskCmd(it.taskId)).get() }
    assertThat(jobs(process).map { it.state }).containsOnly(JobState.COMPLETED).hasSize(5)
  }

  @Test
  fun `tasks that were given up do not keep others away`() = application(maxActiveJobs = 2, maxLockTime = Duration.ofSeconds(3)) {
    val process = deployed()
    val tasks = Tasks()
    subscribe(process.id, tasks)
    repeat(2) { engine.client.startInstance(process.id) }
    tasks.awaitEnd(2)

    val started = Instant.now()
    val instance = engine.client.startInstance(process.id).key

    eventually { tasks.all.any { it.instance == "$instance" } }
    // At once would be possible only with a slot for each that was given up.
    assertThat(Duration.between(started, tasks.all.first { it.instance == "$instance" }.at)).isLessThan(Duration.ofSeconds(2))
  }

  @Test
  fun `a task whose instance is cancelled ends within half a lock time, and its slot does not keep others away`() = application(maxActiveJobs = 1) {
    val process = deployed()
    val tasks = Tasks()
    subscribe(process.id, tasks)
    val instance = engine.client.startInstance(process.id).key
    tasks.await()

    engine.requests.cancel(instance)
    val cancelled = Instant.now()

    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    val noticed = Duration.between(cancelled, Instant.now())
    // A second on top for a slow machine.
    assertThat(noticed).isLessThan(LOCK.dividedBy(2).plusSeconds(1))
    val started = Instant.now()
    engine.client.startInstance(process.id)
    val waited = Duration.between(started, tasks.await(2).at)
    println("MEASURED cancelled: noticed after ${noticed.toMillis()} ms, the next task after ${waited.toMillis()} ms, with a lock of $LOCK and a cap of one")
  }

  @Test
  fun `twelve handlers on four threads wait for their own completion, and all complete`() = application(handlerThreads = 4) {
    val process = deployed()
    val tasks = Tasks { completion.completeTask(CompleteTaskCmd(it.taskId)).get() }
    subscribe(process.id, tasks)

    repeat(12) { engine.client.startInstance(process.id) }

    tasks.awaitEnd(12)
    assertThat(tasks.ended.map { it.reason }).containsOnly(TaskInformation.COMPLETE)
    assertThat(jobs(process).map { it.state }).containsOnly(JobState.COMPLETED).hasSize(12)
  }

  @Test
  fun `no task is delivered twice while every thread is blocked for three lock times`() = application(handlerThreads = 2) {
    val process = deployed()
    // Two that hold both threads, and four that wait in the queue meanwhile.
    val running = AtomicInteger()
    val tasks = Tasks { if (running.incrementAndGet() <= 2) Thread.sleep(LOCK.multipliedBy(3).toMillis()) }
    subscribe(process.id, tasks)

    repeat(6) { engine.client.startInstance(process.id) }

    tasks.await(6)
    Thread.sleep(LOCK.toMillis())
    assertThat(tasks.all.map { it.taskId }).doesNotHaveDuplicates().hasSize(6)
    assertThat(tasks.ended).isEmpty()
  }

  /** The connection hangs, so that every extension waits for its time to be over. The job stream has a connection of its own. */
  @Test
  fun `locks outlive an engine that does not answer for a while`() {
    val relay = TcpRelay.to(ZenBpmEngineContainer.shared().restAddress.removePrefix("http://"))
    val process = deployed()
    relay.use {
      EngineUnderTest("http://${relay.address}", requestTimeout = Duration.ofSeconds(1)).use { behindRelay ->
        ApplicationUnderTest(behindRelay, configuration(lockTime = Duration.ofSeconds(8), maxActiveJobs = 50)).use { application ->
          val tasks = Tasks()
          application.start().subscribe(process.id, tasks)
          repeat(40) { engine.client.startInstance(process.id) }
          tasks.await(40)

          // Every first extension falls into this.
          Thread.sleep(3_000)
          relay.swallow(true)
          Thread.sleep(3_000)
          relay.swallow(false)
          Thread.sleep(8_000)

          assertThat(tasks.all.map { it.taskId }).doesNotHaveDuplicates().hasSize(40)
          assertThat(tasks.ended).isEmpty()
        }
      }
    }
  }

  private fun configuration(
    lockTime: Duration = LOCK, maxLockTime: Duration = Duration.ofHours(1), handlerThreads: Int = 32, maxActiveJobs: Int = 32,
  ) = ServiceTaskDeliveryConfiguration(lockTime = lockTime, maxLockTime = maxLockTime, handlerThreads = handlerThreads, maxActiveJobs = maxActiveJobs, shutdownGrace = Duration.ZERO)

  private fun application(maxLockTime: Duration = Duration.ofHours(1), handlerThreads: Int = 32, maxActiveJobs: Int = 32, test: ApplicationUnderTest.() -> Unit) =
    ApplicationUnderTest(engine, configuration(maxLockTime = maxLockTime, handlerThreads = handlerThreads, maxActiveJobs = maxActiveJobs)).use { it.start().test() }

  private fun deployed() = TestModel.bpmn("service-task").also { engine.client.deployProcess(it.content) }

  private fun jobs(process: TestModel) = engine.client.jobs(JobFilter(type = process.id)).items

  private companion object {
    val LOCK: Duration = Duration.ofSeconds(2)
  }
}
