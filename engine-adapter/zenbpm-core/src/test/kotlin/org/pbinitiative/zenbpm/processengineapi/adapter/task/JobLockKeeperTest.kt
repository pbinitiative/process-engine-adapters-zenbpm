/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.CLIENT_ID
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.job
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.jobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.unavailable
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** What the lock keeper does when the engine answers at an awkward moment, or not at all. The locks are a second long. */
internal class JobLockKeeperTest {

  private class Extension(val job: Long, val duration: Duration, val clientId: String, val token: Long) {
    val at: Instant = Instant.now()
  }

  private var underTest = DeliveryUnderTest(ServiceTaskDeliveryConfiguration(lockTime = LOCK))
  private val extensions = CopyOnWriteArrayList<Extension>()
  private val answer = CountDownLatch(1)

  @AfterEach
  fun close() {
    answer.countDown()
    underTest.close()
  }

  private fun started(maxLockTime: Duration = Duration.ofHours(1), handlerThreads: Int = 4, maxActiveJobs: Int = 32): DeliveryUnderTest {
    underTest = DeliveryUnderTest(ServiceTaskDeliveryConfiguration(lockTime = LOCK, maxLockTime = maxLockTime, handlerThreads = handlerThreads, maxActiveJobs = maxActiveJobs))
    whenever(underTest.client.extendLock(any(), any(), any(), any())).doAnswer {
      val extension = Extension(it.getArgument(0), it.getArgument(1), it.getArgument(2), it.getArgument(3))
      extensions += extension
      onExtension(extension)
      Instant.now() + LOCK
    }
    whenever(underTest.client.job(any())).doAnswer { jobRef(it.getArgument(0), jobState) }
    return underTest.start()
  }

  // Variables, because a mock must not be taught something new while other threads call it.
  @Volatile
  private var onExtension: (Extension) -> Unit = { }

  @Volatile
  private var jobState = JobState.ACTIVE

  /** What the engine does with an extension, besides taking it. */
  private fun extended(then: (Extension) -> Unit) {
    onExtension = then
  }

  private fun jobIs(state: JobState) {
    jobState = state
  }

  private fun open(tasks: Tasks = Tasks(), key: Long = 1): Tasks {
    underTest.subscribe(tasks)
    underTest.push(job(key, token = 7))
    tasks.await()
    return tasks
  }

  @Test
  fun `the lock of an open task is extended at half its time, in the name of its delivery, until the task is completed`() {
    started()
    val begun = Instant.now()
    val tasks = open()

    eventually { extensions.size == 3 }
    underTest.completion.completeTask(CompleteTaskCmd("1")).get()
    val number = extensions.size
    Thread.sleep(LOCK.toMillis())

    assertThat(extensions.first().let { listOf(it.job, it.duration, it.clientId, it.token) }).containsExactly(1L, LOCK, CLIENT_ID, 7L)
    assertThat(Duration.between(begun, extensions.first().at)).isBetween(Duration.ofMillis(400), Duration.ofMillis(950))
    assertThat(extensions).hasSize(number)
    assertThat(tasks.ended).hasSize(1)
  }

  @Test
  fun `the lock of a job that waits for a thread is extended as well`() {
    started(handlerThreads = 1)
    val busy = Tasks { answer.await() }
    open(busy)

    underTest.push(job(2))

    eventually { extensions.any { it.job == 2L } }
    assertThat(busy.all).hasSize(1)
  }

  @Test
  fun `a lock time of a subscription is that of its jobs`() {
    started()
    val tasks = Tasks()
    underTest.subscribe(tasks, mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "2000"))

    underTest.push(job(1))

    eventually { extensions.isNotEmpty() }
    assertThat(extensions.first().duration).isEqualTo(Duration.ofSeconds(2))
  }

  // A command of the application is under way

  /** The engine has carried the completion out, and its answer is still on its way. */
  @ParameterizedTest
  @CsvSource("true", "false")
  fun `a task that is being completed is left to its completion`(lockIsLost: Boolean) {
    started()
    whenever(underTest.client.completeJob(any(), any())).doAnswer {
      if (lockIsLost) extended { throw lost() } else jobIs(JobState.COMPLETED)
      answer.await()
    }
    val tasks = open()

    val future = underTest.completion.completeTask(CompleteTaskCmd("1"))
    Thread.sleep(LOCK.multipliedBy(2).toMillis())
    assertThat(tasks.ended).isEmpty()
    answer.countDown()
    future.get()

    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @Test
  fun `past the maximum a task that is being completed is kept locked, and not looked after without a pause`() {
    started(maxLockTime = LOCK)
    whenever(underTest.client.completeJob(any(), any())).doAnswer { answer.await() }
    val tasks = open()

    val future = underTest.completion.completeTask(CompleteTaskCmd("1"))
    Thread.sleep(LOCK.multipliedBy(3).toMillis())
    assertThat(tasks.ended).isEmpty()
    assertThat(extensions).hasSizeBetween(3, 10)
    answer.countDown()
    future.get()

    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  // The end

  @Test
  fun `a task that is open for longer than the maximum is given up, and its next delivery is a new one`() {
    started(maxLockTime = Duration.ofSeconds(2))
    val begun = Instant.now()
    val tasks = open()

    val end = tasks.awaitEnd()
    assertThat(end.reason).isEqualTo(TaskInformation.DELETE)
    assertThat(Duration.between(begun, Instant.now())).isGreaterThan(Duration.ofMillis(1_900))
    underTest.push(job(1, token = 8))

    assertThat(tasks.await(2).taskId).isEqualTo("1")
  }

  /** A round at half the lock would be two seconds late. */
  @Test
  fun `the maximum ends a task at its time, and not with the next round`() {
    started(maxLockTime = Duration.ofMillis(4_500))
    val tasks = Tasks()
    underTest.subscribe(tasks, mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "4000"))
    val begun = Instant.now()

    underTest.push(job(1))
    tasks.awaitEnd()

    assertThat(Duration.between(begun, Instant.now())).isBetween(Duration.ofMillis(4_400), Duration.ofMillis(5_500))
  }

  @Test
  fun `a subscription that asks for a longer lock than the maximum gets it`() {
    started(maxLockTime = LOCK)
    val tasks = Tasks()
    underTest.subscribe(tasks, mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "4000"))
    val begun = Instant.now()

    underTest.push(job(1))
    tasks.awaitEnd()

    assertThat(Duration.between(begun, Instant.now())).isGreaterThan(Duration.ofMillis(3_900))
  }

  @ParameterizedTest
  @EnumSource(names = ["COMPLETED", "TERMINATED", "FAILED"])
  fun `a task whose job has ended is ended, without another extension`(state: JobState) {
    started()
    jobIs(state)
    val tasks = open()

    assertThat(tasks.awaitEnd().reason).isEqualTo(if (state == JobState.COMPLETED) TaskInformation.COMPLETE else TaskInformation.DELETE)

    assertThat(extensions).isEmpty()
  }

  @Test
  fun `a job that cannot be found or read, or has an unknown state, is no reason to end its task`() {
    started()
    doThrow(unavailable()).doReturn(null).doAnswer { jobRef(1, JobState.UNKNOWN) }.whenever(underTest.client).job(any())
    val tasks = open()

    eventually { extensions.size == 4 }

    assertThat(tasks.ended).isEmpty()
  }

  @ParameterizedTest
  @EnumSource(names = ["ACTIVE", "COMPLETED"])
  fun `a task whose lock is lost is ended when the job does not come again, and until then its lock is left alone`(state: JobState) {
    started()
    extended {
      jobIs(state)
      throw lost()
    }
    val begun = Instant.now()

    assertThat(open().awaitEnd().reason).isEqualTo(if (state == JobState.COMPLETED) TaskInformation.COMPLETE else TaskInformation.DELETE)

    assertThat(Duration.between(begun, Instant.now())).isGreaterThan(Duration.ofSeconds(5))
    assertThat(extensions).hasSize(1)
  }

  /** The end of the stream makes the engine give up the locks, and the repeats come when it is back. */
  @Test
  fun `a task whose lock is lost waits for its job while the stream is away, and is kept locked again after that`() {
    started()
    extended {
      underTest.streamState = JobStreamState.Down(Instant.now(), 1, "cut")
      if (it.token == 7L) throw lost()
    }
    val tasks = open()
    eventually { extensions.size == 1 }
    Thread.sleep(7_000)
    assertThat(tasks.ended).isEmpty()

    underTest.streamState = JobStreamState.Connected
    Thread.sleep(1_000)
    underTest.push(job(1, token = 8))

    eventually { extensions.count { it.token == 8L } == 3 }
    assertThat(tasks.ended).isEmpty()
    assertThat(tasks.all).hasSize(1)
  }

  /** Later than expected, while the keeper reads the job for the last time. */
  @Test
  fun `a job that comes again during the last look at a lost lock is kept`() {
    started()
    val looking = CountDownLatch(1)
    extended { if (it.token == 7L) throw lost() }
    whenever(underTest.client.job(any())).doAnswer {
      if (extensions.isNotEmpty() && underTest.openDeliveries[1]?.token == 7L) {
        looking.countDown()
        answer.await()
      }
      jobRef(1)
    }
    val tasks = open()
    looking.await()

    val log = logged {
      underTest.push(job(1, token = 8))
      answer.countDown()
      eventually { extensions.count { it.token == 8L } == 3 }
    }

    assertThat(tasks.ended).isEmpty()
    assertThat(tasks.all).hasSize(1)
    assertThat(log).doesNotContain("PROCESS-ENGINE-ZENBPM-126")
  }

  @Test
  fun `the maximum ends a task whose lock is lost as well, and a repeat after that is a new delivery`() {
    started(maxLockTime = Duration.ofSeconds(2))
    extended {
      underTest.streamState = JobStreamState.Down(Instant.now(), 1, "cut")
      throw lost()
    }
    val begun = Instant.now()
    val tasks = open()

    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    assertThat(Duration.between(begun, Instant.now())).isLessThan(Duration.ofSeconds(4))
    underTest.push(job(1, token = 8))

    tasks.await(2)
  }

  @Test
  fun `a task whose lock is lost is left to its completion, however long that takes`() {
    started()
    whenever(underTest.client.completeJob(any(), any())).doAnswer { answer.await() }
    extended { throw lost() }
    val tasks = open()

    val future = underTest.completion.completeTask(CompleteTaskCmd("1"))
    Thread.sleep(8_000)
    assertThat(tasks.ended).isEmpty()
    answer.countDown()
    future.get()

    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  // An engine that does not answer

  @Test
  fun `an extension that is not answered holds up no other`() {
    started()
    extended { if (it.job == 1L) answer.await() }
    val tasks = open()

    (2L..50L).forEach { underTest.push(job(it)) }

    eventually { (2L..50L).all { key -> extensions.count { it.job == key } >= 2 } }
    assertThat(tasks.ended).isEmpty()
  }

  @Test
  fun `an extension that failed is tried again soon, also after the lock, and an outage is one warning`() {
    started()
    extended { throw unavailable() }

    val log = logged {
      val tasks = open()
      underTest.push(job(2))
      Thread.sleep(LOCK.multipliedBy(2).toMillis())
      assertThat(tasks.ended).isEmpty()
      assertThat(extensions.count { it.job == 1L }).isGreaterThan(5)
    }
    assertThat(log).containsOnlyOnce("PROCESS-ENGINE-ZENBPM-127")

    extended { }
    val number = extensions.size
    eventually { extensions.size >= number + 4 }
    val nextOutage = logged {
      extended { throw unavailable() }
      Thread.sleep(LOCK.toMillis())
    }
    assertThat(nextOutage).containsOnlyOnce("PROCESS-ENGINE-ZENBPM-127")
  }

  @Test
  fun `a delivery without a token is not extended, and ends with its lock`() {
    started()
    val tasks = Tasks()
    underTest.subscribe(tasks)
    val begun = Instant.now()

    val log = logged {
      underTest.push(job(1, token = null))
      tasks.awaitEnd()
    }

    assertThat(Duration.between(begun, Instant.now())).isGreaterThan(Duration.ofMillis(950))
    assertThat(extensions).isEmpty()
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-128")
  }

  // Repeats and the stop

  @Test
  fun `after a repeat its token is used, and its lock time`() {
    started()
    val long = underTest.subscribe(Tasks(), mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "600000"))
    val tasks = Tasks()
    underTest.subscribe(tasks)
    // The lock of ten minutes has settled.
    val jobKey = 1L
    underTest.push(job(jobKey, token = 7, receivedAt = Instant.now().plusSeconds(11)))
    eventually { underTest.openDeliveries[jobKey] != null }
    underTest.unsubscribe(long)

    underTest.push(job(jobKey, token = 8))

    eventually { extensions.isNotEmpty() }
    assertThat(extensions.first().token).isEqualTo(8)
    assertThat(extensions.first().duration).isEqualTo(LOCK)
  }

  @Test
  fun `a lock that was lost while a repeat took its place ends nothing`() {
    started()
    extended {
      if (it.token == 7L) {
        underTest.push(job(1, token = 8))
        throw lost()
      }
    }
    val tasks = open()

    eventually { extensions.count { it.token == 8L } == 2 }

    assertThat(tasks.ended).isEmpty()
    assertThat(tasks.all).hasSize(1)
  }

  /** The end of the stream makes the engine give up every lock, and the tasks go to another instance. */
  @Test
  fun `the stop ends all extensions and no task, and locks are kept for as long as it waits for handlers`() {
    started()
    val tasks = open(Tasks { answer.await() })

    val closing = kotlin.concurrent.thread { underTest.delivery.close() }
    eventually { extensions.size >= 3 }
    assertThat(underTest.told).doesNotContain("close")
    extended { throw lost() }
    answer.countDown()
    closing.join()
    val number = extensions.size
    Thread.sleep(LOCK.toMillis())

    assertThat(extensions).hasSize(number)
    verify(underTest.client, never()).failJob(any(), any())
    assertThat(tasks.all).hasSize(1)
  }

  // Slots

  @Test
  fun `the cap is raised by the tasks that are open after their handler returned, and lowered when they end`() {
    started(maxActiveJobs = 2, handlerThreads = 2)
    val running = Tasks { if (it.taskId == "1") answer.await() }
    underTest.subscribe(running)

    (1L..11L).forEach { underTest.push(job(it)) }
    eventually { underTest.told.last() == "subscribe charge PT1S 12" }
    // Those of the burst that come later than the first.
    Thread.sleep(300)
    // A burst is one change, or a few where the machine is slow.
    assertThat(underTest.told).hasSizeLessThan(8)
    (2L..11L).forEach { underTest.completion.completeTask(CompleteTaskCmd("$it")).get() }
    eventually { underTest.told.last() == "subscribe charge PT1S 2" }
    answer.countDown()
    eventually { underTest.told.last() == "subscribe charge PT1S 3" }
  }

  /** The engine counts such a job until its lock lapses, whatever became of the task here. */
  @Test
  fun `a task that was given up holds its slot until its lock lapsed`() {
    started(maxLockTime = Duration.ofMillis(1_200), maxActiveJobs = 2)
    val tasks = open()
    eventually { underTest.told.last().endsWith(" 3") }

    tasks.awaitEnd()

    Thread.sleep(500)
    assertThat(underTest.told.last()).endsWith(" 3")
    eventually { underTest.told.last().endsWith(" 2") }
  }

  @ParameterizedTest
  @CsvSource("TERMINATED, 3", "FAILED, 3", "COMPLETED, 2")
  fun `a job that has ended holds its slot until its lock lapsed, unless it was completed`(state: JobState, cap: Int) {
    started(maxActiveJobs = 2)
    jobIs(state)
    val tasks = open()
    eventually { underTest.told.last().endsWith(" 3") }

    tasks.awaitEnd()

    Thread.sleep(500)
    assertThat(underTest.told.last()).endsWith(" $cap")
    eventually { underTest.told.last().endsWith(" 2") }
  }

  @Test
  fun `a job that could not go back holds its slot until its lock lapsed`() {
    started(maxActiveJobs = 2)
    whenever(underTest.client.failJob(any(), any())).doThrow(unavailable())
    underTest.subscribe(Tasks { error("no") })
    underTest.subscribe(Tasks(), mapOf(CommonRestrictions.ACTIVITY_ID to "a"), jobType = "other")

    underTest.push(job(1))
    underTest.push(job(2, type = "other", elementId = "b"))

    eventually { underTest.openDeliveries[1] == null && "subscribe other PT1S 3" in underTest.told && "subscribe charge PT1S 3" in underTest.told }
    eventually { underTest.told.takeLast(2).all { it.endsWith(" 2") } }
  }

  @Test
  fun `more open tasks than the engine allows are reported once`() {
    started(maxActiveJobs = 999)
    val log = logged {
      underTest.subscribe(Tasks())
      (1L..3L).forEach { underTest.push(job(it)) }
      eventually { underTest.told.last().endsWith(" 1002") }
      underTest.push(job(4))
      eventually { underTest.told.last().endsWith(" 1003") }
    }

    assertThat(log).containsOnlyOnce("PROCESS-ENGINE-ZENBPM-129")
  }

  private fun lost() = ZenBpmException.LockLost("the lock is lost", "POST", "/v1/jobs/1/extend-lock", 409)

  private companion object {
    val LOCK: Duration = Duration.ofSeconds(1)
  }
}
