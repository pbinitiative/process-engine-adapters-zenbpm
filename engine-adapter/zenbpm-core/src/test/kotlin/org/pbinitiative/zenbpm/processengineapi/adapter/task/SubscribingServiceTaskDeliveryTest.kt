/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskTerminationHandler
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.CLIENT_ID
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.gone
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.instanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.job
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.jobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.unavailable
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal class SubscribingServiceTaskDeliveryTest {

  private var underTest = DeliveryUnderTest()
  private val release = CountDownLatch(1)

  @AfterEach
  fun close() {
    release.countDown()
    underTest.close()
  }

  private fun configured(
    handlerThreads: Int = 4,
    shutdownGrace: Duration = Duration.ofSeconds(20),
    retryTimeout: Duration? = null,
  ) = DeliveryUnderTest(ServiceTaskDeliveryConfiguration(handlerThreads = handlerThreads, shutdownGrace = shutdownGrace, retryTimeout = retryTimeout)).also { underTest = it }

  // Subscriptions of the stream

  @Test
  fun `subscriptions of one job type share one of the stream, with the longest lock time, and the last one ends it`() {
    underTest.start()

    val configured = underTest.subscribe(Tasks())
    val longer = underTest.subscribe(Tasks(), mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "600000"))
    val shorter = underTest.subscribe(Tasks(), mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "1000"))
    underTest.unsubscribe(longer)
    underTest.unsubscribe(configured)
    underTest.unsubscribe(shorter)

    assertThat(underTest.told).containsExactly(
      "subscribe charge PT5M 32", "subscribe charge PT10M 32", "subscribe charge PT10M 32",
      "subscribe charge PT5M 32", "subscribe charge PT1S 32", "unsubscribe charge",
    )
  }

  @Test
  fun `what was subscribed before the start is subscribed when it starts, also without the API`() {
    val handle = underTest.subscribe(Tasks())
    underTest.unsubscribe(handle)
    underTest.repository.createTaskSubscription(handle as TaskSubscriptionHandle)
    underTest.told.clear()

    underTest.start()

    assertThat(underTest.told).containsExactly("subscribe charge PT5M 32")
  }

  @Test
  fun `nothing is subscribed after the end, and the application may still unsubscribe`() {
    underTest.start()
    val subscription = underTest.subscribe(Tasks())
    val other = underTest.subscribe(Tasks())

    underTest.delivery.close()
    underTest.unsubscribe(subscription)
    underTest.unsubscribe(other)
    underTest.subscribe(Tasks())

    assertThat(underTest.told).endsWith("unsubscribe charge", "close").hasSize(4)
  }

  @Test
  fun `the lock of a job that arrives right after a change is counted with the shorter time`() {
    val types = JobTypeSubscriptions(underTest.stream, underTest.repository, ServiceTaskDeliveryConfiguration(), DeliveryTimer())
    val short = underTest.subscribe(Tasks(), mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "2000"))
    types.update("charge")
    underTest.subscribe(Tasks())
    types.update("charge")

    val atOnce = job(1)
    val later = job(2, receivedAt = atOnce.receivedAt.plusSeconds(60))
    assertThat(types.lockOf(atOnce).end).isEqualTo(atOnce.receivedAt.plusSeconds(2))
    assertThat(types.lockOf(atOnce).time).isEqualTo(Duration.ofMinutes(5))
    assertThat(types.lockOf(later).end).isEqualTo(later.receivedAt.plusSeconds(300))
    // A second change within that time does not make the first one forgotten.
    underTest.unsubscribe(short)
    underTest.subscribe(Tasks(), mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "600000"))
    types.update("charge")
    assertThat(types.lockOf(job(3)).let { it.time to it.end.isBefore(Instant.now().plusSeconds(3)) }).isEqualTo(Duration.ofMinutes(10) to true)
  }

  // Delivery

  @Test
  fun `a task has its reason, what the job says about itself and its headers`() {
    val tasks = Tasks()
    underTest.start().subscribe(tasks)

    underTest.push(job(1))

    assertThat(tasks.await().taskId).isEqualTo("1")
    assertThat(tasks.await().information.meta).containsAllEntriesOf(
      mapOf(
        "reason" to "create", "activityId" to "task", "topicName" to "charge", "retries" to "3", "creationDate" to "2026-12-29T10:00:00Z",
        "header.url" to "https://example.com", "processInstanceId" to "77", "processDefinitionId" to "5", "processDefinitionKey" to "process",
      )
    )
    assertThat(tasks.await().information.getMetaValueAsOffsetDate("creationDate")).isNotNull()
    assertThat(underTest.repository.getActiveSubscriptionForTask("1")).isNotNull()
  }

  @Test
  fun `the job of a user task goes back and a warning names its type, and the job of a listener is delivered`() {
    val tasks = Tasks()
    underTest.start().subscribe(tasks)

    val log = logged {
      underTest.push(job(1, elementType = "USER_TASK"))
      underTest.push(job(2, elementType = "USER_TASK"))
      underTest.awaitFailure(2)
      underTest.push(job(3, elementType = "USER_TASK", listenerEventType = "start"))
      tasks.await()
    }

    assertThat(tasks.all.map { it.taskId }).containsExactly("3")
    assertThat(underTest.failures.map { it.second.retries }).containsOnly(3)
    assertThat(log).containsOnlyOnce("PROCESS-ENGINE-ZENBPM-107").contains("'charge'")
  }

  @Test
  fun `the instance is read once for ten tasks, and not for a job whose element nobody wants`() {
    val tasks = Tasks()
    underTest.start().subscribe(tasks, mapOf(CommonRestrictions.ACTIVITY_ID to "task"))

    (1L..10L).forEach { underTest.push(job(it)) }
    underTest.push(job(11, elementId = "other", instance = 78))

    tasks.await(10)
    underTest.awaitFailure()
    verify(underTest.client).instance(any())
    verify(underTest.client).instance(DeliveryUnderTest.INSTANCE)
  }

  @Test
  fun `the job is read only for a subscription that names an element instance`() {
    val tasks = Tasks()
    whenever(underTest.client.job(any())).doAnswer { jobRef(it.getArgument(0)) }
    val plain = underTest.start().subscribe(tasks)
    underTest.push(job(1))
    tasks.await()
    verify(underTest.client, never()).job(any())
    underTest.unsubscribe(plain)
    underTest.subscribe(tasks, mapOf(CommonRestrictions.EXECUTION_ID to "9"))

    underTest.push(job(2))

    assertThat(tasks.await(2).information.meta).containsEntry(CommonRestrictions.EXECUTION_ID, "9").containsEntry(CommonRestrictions.ACTIVITY_INSTANCE_ID, "9")
  }

  @Test
  fun `a job whose instance cannot be read goes back, and nobody is told that no subscription accepts it`() {
    whenever(underTest.client.instance(any())).doThrow(ZenBpmException.Permanent("no", "GET", "/", 500))
    val tasks = Tasks()
    underTest.start().subscribe(tasks)

    val log = logged {
      underTest.push(job(1))
      underTest.awaitFailure()
    }

    assertThat(underTest.failures.single().second.retries).isEqualTo(3)
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-115").doesNotContain("PROCESS-ENGINE-ZENBPM-109")
    assertThat(tasks.all).isEmpty()
    assertThat(tasks.ended).isEmpty()
    assertThat(underTest.openDeliveries[1]).isNull()
  }

  @Test
  fun `a task goes to the oldest subscription that accepts it, and to none that ended during the read of its instance`() {
    val reading = CountDownLatch(1)
    whenever(underTest.client.instance(any())).doAnswer {
      reading.countDown()
      release.await()
      instanceRef(it.getArgument(0))
    }
    val (gone, other, oldest, youngest) = List(4) { Tasks() }
    underTest.start()
    val ended = underTest.subscribe(gone)
    underTest.subscribe(other, mapOf(CommonRestrictions.PROCESS_DEFINITION_KEY to "another"))
    underTest.subscribe(oldest)
    underTest.subscribe(youngest)

    underTest.push(job(1))
    reading.await()
    underTest.unsubscribe(ended)
    release.countDown()

    oldest.await()
    assertThat(listOf(gone, other, youngest).flatMap { it.all }).isEmpty()
  }

  @Test
  fun `a lock that is much shorter than it was asked for is reported once`() {
    val tasks = Tasks()
    underTest.start().subscribe(tasks)

    val log = logged {
      underTest.push(job(1, lockUntil = Instant.now().plusSeconds(200)))
      tasks.await()
      underTest.push(job(2, lockUntil = Instant.now().plusSeconds(100)))
      underTest.push(job(3, lockUntil = Instant.now().plusSeconds(100)))
      tasks.await(3)
    }

    assertThat(log).containsOnlyOnce("PROCESS-ENGINE-ZENBPM-130").contains("The engine locked the job 2")
  }

  // A handler that fails

  @Test
  fun `a handler that throws fails its task in the name of its delivery, without a count and a pause of its own`() {
    val tasks = Tasks { throw IllegalStateException("no money") }
    underTest.start().subscribe(tasks)

    underTest.push(job(1, token = 7))

    assertThat(underTest.awaitFailure()).isEqualTo(JobFailure("java.lang.IllegalStateException: no money", clientId = CLIENT_ID, deliveryToken = 7))
    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    assertThat(tasks.awaitEnd().meta["activityId"]).isEqualTo("task")
    assertThat(underTest.repository.getActiveSubscriptionForTask("1")).isNull()
    assertThat(underTest.openDeliveries[1]).isNull()
  }

  @Test
  fun `the configured pause is sent with the failure, and an Error fails the task as well`() {
    val tasks = Tasks { throw NoClassDefFoundError("missing") }
    configured(retryTimeout = Duration.ofSeconds(5)).start().subscribe(tasks)

    underTest.push(job(1))

    assertThat(underTest.awaitFailure()).isEqualTo(
      JobFailure("java.lang.NoClassDefFoundError: missing", retryBackoff = Duration.ofSeconds(5), clientId = CLIENT_ID, deliveryToken = 1)
    )
  }

  @Test
  fun `a task that cannot be failed ends for the application, so that its next delivery is a new one`() {
    whenever(underTest.client.failJob(any(), any())).doThrow(unavailable())
    val tasks = Tasks { if (it.information.meta["header.url"] != null && it.payload["ok"] != true) error("first") }
    underTest.start().subscribe(tasks)

    val log = logged {
      underTest.push(job(1, token = 1))
      assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    }
    underTest.push(job(1, token = 2) { mapOf("ok" to true) })

    assertThat(tasks.await(2).payload).isEqualTo(mapOf("ok" to true))
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-114")
  }

  /** The engine refuses the failure of a delivery that was superseded. When the new one was adopted, nobody else would fail it. */
  @Test
  fun `a failure that a repeat overtakes is reported again in the name of the repeat`() {
    val refused = CountDownLatch(1)
    whenever(underTest.client.failJob(any(), any())).doAnswer {
      val failure = it.getArgument<JobFailure>(1)
      if (failure.deliveryToken == 1L) {
        underTest.push(job(1, token = 2))
        refused.countDown()
        throw gone()
      }
      underTest.failures += 1L to failure
    }
    val tasks = Tasks { error("no") }
    underTest.start().subscribe(tasks)

    underTest.push(job(1, token = 1))

    assertThat(underTest.awaitFailure().deliveryToken).isEqualTo(2)
    tasks.awaitEnd()
    assertThat(tasks.all).hasSize(1)
    assertThat(tasks.ended).hasSize(1)
  }

  @Test
  fun `variables nobody can read fail the job once a subscription accepts it, and the handler is not called`() {
    val tasks = Tasks()
    underTest.start().subscribe(tasks, mapOf(CommonRestrictions.ACTIVITY_ID to "task"))
    val unreadable = { throw IllegalArgumentException("The variables cannot be read.") }

    underTest.push(job(1, elementId = "other", variables = unreadable))
    assertThat(underTest.awaitFailure().retries).isEqualTo(3)
    val log = logged {
      underTest.push(job(2, variables = unreadable))
      underTest.awaitFailure(2)
    }

    // Nobody shall look for the fault in the handler.
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-131").doesNotContain("PROCESS-ENGINE-ZENBPM-113")
    assertThat(underTest.awaitFailure(2).retries).isNull()
    assertThat(underTest.failures[1].second.message).contains("The variables cannot be read.")
    eventually { underTest.openDeliveries[2] == null }
    assertThat(tasks.all).isEmpty()
    assertThat(tasks.ended).isEmpty()
  }

  /** Nobody would work on the job otherwise, while its lock is kept for an hour. */
  @Test
  fun `an Error before the handler is called leaves no job behind`() {
    whenever(underTest.client.instance(2)).doAnswer { throw StackOverflowError() }
    val tasks = Tasks()
    underTest.start().subscribe(tasks)

    underTest.push(job(1) { throw NoClassDefFoundError("missing") })
    assertThat(underTest.awaitFailure()).isEqualTo(JobFailure("java.lang.NoClassDefFoundError: missing", clientId = CLIENT_ID, deliveryToken = 1))
    underTest.push(job(2, instance = 2))

    assertThat(underTest.awaitFailure(2).retries).isEqualTo(3)
    eventually { underTest.openDeliveries[1] == null && underTest.openDeliveries[2] == null }
    assertThat(tasks.all).isEmpty()
  }

  /** The caller of the end may believe that no handler is called after it. */
  @ParameterizedTest
  @CsvSource("true, true", "true, false", "false, true", "false, false")
  fun `a handler is not called when its subscription or the delivery ended while the variables were read`(readable: Boolean, unsubscribed: Boolean) {
    configured(shutdownGrace = Duration.ZERO).start()
    val tasks = Tasks()
    val subscription = underTest.subscribe(tasks)
    val reading = CountDownLatch(1)
    underTest.push(job(1) {
      reading.countDown()
      release.await()
      if (readable) emptyMap() else error("unreadable")
    })
    reading.await()

    if (unsubscribed) underTest.unsubscribe(subscription) else underTest.delivery.close()
    release.countDown()

    if (unsubscribed) {
      // It goes back, and spends no retry.
      assertThat(underTest.awaitFailure().retries).isEqualTo(3)
    } else {
      Thread.sleep(200)
      assertThat(underTest.failures).isEmpty()
    }
    assertThat(tasks.all).isEmpty()
  }

  @Test
  fun `a termination handler that throws is logged, and the task has ended`() {
    val tasks = Tasks { error("no") }
    underTest.start()
    val api = ZenBpmTaskSubscriptionApiImpl(underTest.repository, listOf(underTest.delivery))
    api.subscribeForTask(
      SubscribeForTaskCmd(
        emptyMap(), TaskType.EXTERNAL, "charge", null, tasks, TaskTerminationHandler { throw StackOverflowError() }
      )
    )

    val log = logged {
      underTest.push(job(1, attempt = 1))
      eventually { underTest.failures.size == 1 && underTest.openDeliveries[1] == null }
      underTest.push(job(1, attempt = 2, token = 2))
      tasks.await(2)
    }

    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-104")
  }

  // Repeats

  @Test
  fun `a repeat with the same attempt does not call the handler again, whether it runs, has returned or was not called yet`() {
    configured(handlerThreads = 1).start()
    val tasks = Tasks { if (it.taskId == "2") release.await() }
    underTest.subscribe(tasks)

    underTest.push(job(1, token = 1))
    tasks.await(1)
    underTest.push(job(2, token = 1))
    tasks.await(2)
    underTest.push(job(3, token = 1))
    listOf(1L, 2L, 3L).forEach { underTest.push(job(it, token = 2)) }
    release.countDown()

    tasks.await(3)
    underTest.push(job(4))
    tasks.await(4)
    assertThat(tasks.all.map { it.taskId }).containsExactly("1", "2", "3", "4")
    assertThat(tasks.ended).isEmpty()
    assertThat(underTest.openDeliveries[3]?.named(JobFailure())?.deliveryToken).isEqualTo(2)
  }

  @Test
  fun `a delivery with another attempt ends the one before, and its handler is called after that`() {
    val order = CopyOnWriteArrayList<String>()
    val tasks = Tasks { order += "create ${it.information.meta["retries"]}" }
    underTest.start()
    val handle = underTest.subscribe(tasks) as TaskSubscriptionHandle
    underTest.repository.deleteTaskSubscription(handle)
    underTest.repository.createTaskSubscription(handle.copy(termination = {
      // Longer than a handler would need to overtake it.
      Thread.sleep(200)
      order += "${it.reason} ${it.meta["retries"]}"
    }))

    underTest.push(job(1, attempt = 1, retries = 3))
    tasks.await()
    underTest.push(job(1, attempt = 2, retries = 2, token = 2))
    tasks.await(2)

    assertThat(order).containsExactly("create 3", "delete 3", "create 2")
    assertThat(underTest.repository.getActiveSubscriptionForTask("1")).isNotNull()
    assertThat(underTest.openDeliveries[1]).isNotNull()
  }

  @Test
  fun `a handler waits for the end of an earlier delivery also when one between them ended before its handler was called`() {
    val terminating = CountDownLatch(1)
    val tasks = Tasks()
    // The keeper gives the second delivery up while it waits for the end of the first.
    underTest = DeliveryUnderTest(ServiceTaskDeliveryConfiguration(lockTime = Duration.ofSeconds(1), maxLockTime = Duration.ofSeconds(1))).start()
    val handle = underTest.subscribe(tasks) as TaskSubscriptionHandle
    underTest.repository.deleteTaskSubscription(handle)
    underTest.repository.createTaskSubscription(handle.copy(termination = {
      terminating.countDown()
      release.await()
    }))
    underTest.push(job(1, attempt = 1))
    tasks.await()
    underTest.push(job(1, attempt = 2, retries = 2, token = 2))
    terminating.await()
    eventually { underTest.openDeliveries[1] == null }

    underTest.push(job(1, attempt = 2, retries = 1, token = 3))
    Thread.sleep(300)

    assertThat(tasks.all).hasSize(1)
    release.countDown()
    assertThat(tasks.await(2).information.meta["retries"]).isEqualTo("1")
  }

  @Test
  fun `a delivery that was superseded while it waited for a thread does not reach the handler`() {
    configured(handlerThreads = 1).start()
    val tasks = Tasks { if (it.taskId == "1") release.await() }
    underTest.subscribe(tasks)
    underTest.push(job(1))
    tasks.await()

    underTest.push(job(2, attempt = 1, retries = 3))
    underTest.push(job(2, attempt = 2, retries = 2, token = 2))
    release.countDown()

    assertThat(tasks.await(2).information.meta["retries"]).isEqualTo("2")
    underTest.push(job(3))
    tasks.await(3)
    assertThat(tasks.all.map { it.taskId }).containsExactly("1", "2", "3")
    assertThat(tasks.ended).isEmpty()
  }

  // Jobs nobody accepts

  @Test
  fun `a job that waits for a thread goes back when its subscription ends meanwhile`() {
    configured(handlerThreads = 1).start()
    val tasks = Tasks { release.await() }
    val subscription = underTest.subscribe(tasks)
    underTest.push(job(1))
    tasks.await()
    underTest.push(job(2, attempt = 12, retries = 5, token = 9))

    underTest.unsubscribe(subscription)
    release.countDown()

    val failure = underTest.awaitFailure()
    assertThat(underTest.failures.single().first).isEqualTo(2)
    assertThat(failure.copy(message = null, retryBackoff = null)).isEqualTo(JobFailure(retries = 5, clientId = CLIENT_ID, deliveryToken = 9))
    assertThat(failure.retryBackoff).isBetween(Duration.ZERO, Duration.ofSeconds(8))
    assertThat(tasks.all).hasSize(1)
    assertThat(tasks.ended).isEmpty()
  }

  @Test
  fun `a job that cannot go back is left to its lock, and the next delivery is a new one`() {
    whenever(underTest.client.failJob(any(), any())).doThrow(unavailable()).doThrow(unavailable()).doThrow(unavailable()).doThrow(unavailable())
    val tasks = Tasks()
    underTest.start().subscribe(tasks, mapOf(CommonRestrictions.ACTIVITY_ID to "other"))
    val log = logged {
      underTest.push(job(1))
      eventually { underTest.openDeliveries[1] == null }
      Thread.sleep(500)
    }
    underTest.subscribe(tasks)

    underTest.push(job(1, token = 2))

    tasks.await()
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-111").contains("PROCESS-ENGINE-ZENBPM-109")
  }

  @Test
  fun `the pause grows with the attempt the job came with`() {
    underTest.start().subscribe(Tasks(), mapOf(CommonRestrictions.ACTIVITY_ID to "other"))

    (1L..50L).forEach { underTest.push(job(it, attempt = 74)) }

    eventually { underTest.failures.size == 50 }
    // That chance keeps all fifty of them below is as likely as to win in a lottery many times over.
    assertThat(underTest.failures.map { it.second.retryBackoff!! }).anyMatch { it > Duration.ofSeconds(8) }
  }

  /** A failure that leaves none is an incident, and the job belongs to somebody else. */
  @Test
  fun `a job that has no retries goes back with one`() {
    underTest.start().subscribe(Tasks(), mapOf(CommonRestrictions.ACTIVITY_ID to "other"))

    underTest.push(job(1, retries = 0))

    assertThat(underTest.awaitFailure().retries).isEqualTo(1)
  }

  /**
   * The engine gives the jobs of a type to its clients in turns. Two jobs that go to the wrong one each do so again until one of them overtakes the other, which has to be likely each time. So a
   * pause may also be none.
   */
  @ParameterizedTest
  @CsvSource("0, 2", "1, 2", "10, 2", "11, 4", "12, 8", "14, 32", "15, 60", "16, 60", "74, 60", "2147483647, 60")
  fun `the pause is left to chance, up to two seconds until the tenth attempt, and then up to twice as long each time until the maximum`(attempt: Int, most: Long) {
    val pauses = List(5_000) { unmatchedPause(attempt, Duration.ofMinutes(1)).toSeconds() }

    assertThat(pauses.distinct()).containsExactlyInAnyOrderElementsOf(0..most)
  }

  // The end

  @Test
  fun `the end waits for the handlers that run, starts no other, and closes the stream last`() {
    configured(handlerThreads = 1).start()
    val tasks = Tasks { release.await() }
    underTest.subscribe(tasks)
    underTest.push(job(1))
    tasks.await()
    underTest.push(job(2))

    val closing = thread { underTest.delivery.close() }
    eventually { "unsubscribe charge" in underTest.told }
    closing.join(300)
    assertThat(closing.isAlive).isTrue()
    assertThat(underTest.told).doesNotContain("close")
    release.countDown()
    closing.join(TimeUnit.SECONDS.toMillis(10))

    assertThat(closing.isAlive).isFalse()
    assertThat(underTest.told.last()).isEqualTo("close")
    underTest.push(job(3))
    Thread.sleep(200)
    assertThat(tasks.all).hasSize(1)
    assertThat(underTest.failures).isEmpty()
  }

  @Test
  fun `a handler that throws after the end began does not fail its task`() {
    configured().start()
    val tasks = Tasks {
      release.await()
      error("shut down")
    }
    underTest.subscribe(tasks)
    underTest.push(job(1))
    tasks.await()

    val log = logged {
      val closing = thread { underTest.delivery.close() }
      eventually { "unsubscribe charge" in underTest.told }
      release.countDown()
      closing.join()
    }

    Thread.sleep(200)
    assertThat(underTest.failures).isEmpty()
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-112")
  }

  @Test
  fun `the end does not wait longer than its grace`() {
    configured(shutdownGrace = Duration.ofMillis(200)).start()
    val tasks = Tasks { release.await() }
    underTest.subscribe(tasks)
    underTest.push(job(1))
    tasks.await()

    val log = logged { underTest.delivery.close() }

    assertThat(underTest.told.last()).isEqualTo("close")
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-105: 1 handlers")
  }

  /** The engine gives up every lock with the stream, and the job would go to somebody else while the call that ends it is on its way. */
  @ParameterizedTest
  @ValueSource(strings = ["completion", "failure", "exception", "hand-back"])
  fun `the end waits for a call that is under way when the handler has returned`(what: String) {
    val calling = CountDownLatch(1)
    val answer = { calling.countDown().also { release.await() } }
    doAnswer { answer() }.whenever(underTest.client).completeJob(any(), any())
    doAnswer { answer() }.whenever(underTest.client).failJob(any(), any())
    underTest.start().subscribe(
      Tasks {
        when (what) {
          "completion" -> underTest.completion.completeTask(CompleteTaskCmd(it.taskId))
          "failure" -> underTest.completion.failTask(FailTaskCmd(it.taskId, "no", null))
          else -> error("no")
        }
      },
      restrictions = if (what == "hand-back") mapOf(CommonRestrictions.BUSINESS_KEY to "other") else emptyMap(),
    )
    underTest.push(job(1))
    calling.await()

    val closing = thread { underTest.delivery.close() }
    closing.join(500)
    assertThat(closing.isAlive).isTrue()
    assertThat(underTest.told).doesNotContain("close")
    release.countDown()
    closing.join(TimeUnit.SECONDS.toMillis(10))

    assertThat(underTest.told.last()).isEqualTo("close")
  }

  @Test
  fun `the end waits for handlers and calls within one grace`() {
    configured(shutdownGrace = Duration.ofSeconds(2)).start()
    doAnswer { release.await() }.whenever(underTest.client).completeJob(any(), any())
    val tasks = Tasks {
      underTest.completion.completeTask(CompleteTaskCmd(it.taskId))
      Thread.sleep(1500)
    }
    underTest.subscribe(tasks)
    underTest.push(job(1))
    tasks.await()
    val begun = System.nanoTime()

    val log = logged { underTest.delivery.close() }

    assertThat(Duration.ofNanos(System.nanoTime() - begun)).isLessThan(Duration.ofSeconds(3))
    assertThat(underTest.told.last()).isEqualTo("close")
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-152: 1 commands").doesNotContain("PROCESS-ENGINE-ZENBPM-105")
  }

  @Test
  fun `the end forgets the tasks that are open, and a command for one still names its delivery`() {
    val tasks = Tasks()
    underTest.start().subscribe(tasks)
    (1L..2L).forEach { underTest.push(job(it, token = 7)) }
    tasks.await(2)

    val log = logged { underTest.delivery.close() }

    assertThat(underTest.repository.getDeliveredTaskIds(TaskType.EXTERNAL)).isEmpty()
    underTest.completion.completeTask(CompleteTaskCmd("1")).get()
    // Without the token it would count against whoever has the task now.
    underTest.completion.failTask(FailTaskCmd("2", "late", null)).get()
    assertThat(underTest.failures.single().second.deliveryToken).isEqualTo(7)
    assertThat(tasks.ended).isEmpty()
    assertThat(log).doesNotContain("PROCESS-ENGINE-ZENBPM-105")
  }

  @Test
  fun `a handler is not called when the end began while the variables were read, also within the grace`() {
    configured(handlerThreads = 1).start()
    val tasks = Tasks()
    underTest.subscribe(tasks)
    val reading = CountDownLatch(1)
    underTest.push(job(1) {
      reading.countDown()
      release.await()
      emptyMap()
    })
    reading.await()

    val closing = thread { underTest.delivery.close() }
    eventually { "unsubscribe charge" in underTest.told }
    release.countDown()
    closing.join()

    assertThat(tasks.all).isEmpty()
    assertThat(underTest.failures).isEmpty()
  }

  /** It passed the first look at the end, and the open tasks were forgotten before it was one of them. */
  @Test
  fun `a job that arrives just when the delivery ends is forgotten as well`() {
    underTest.start().subscribe(Tasks())
    val job = spy(job(1))
    doAnswer {
      underTest.delivery.close()
      Instant.now().plusSeconds(300)
    }.whenever(job).lockUntil

    underTest.push(job)

    assertThat(underTest.told.last()).isEqualTo("close")
    assertThat(underTest.openDeliveries[1]?.adopt(job(1, token = 2), JobLock(Instant.now(), Duration.ofMinutes(5)))).isFalse()
  }

  @Test
  fun `the end without a grace warns only of handlers that run`() {
    configured(shutdownGrace = Duration.ZERO).start().subscribe(Tasks())

    assertThat(logged { underTest.delivery.close() }).doesNotContain("PROCESS-ENGINE-ZENBPM-105")
  }

  @Test
  fun `a configuration that cannot work is refused`() {
    listOf(
      { ServiceTaskDeliveryConfiguration(lockTime = Duration.ZERO) },
      { ServiceTaskDeliveryConfiguration(maxLockTime = Duration.ZERO) },
      { ServiceTaskDeliveryConfiguration(handlerThreads = 0) },
      { ServiceTaskDeliveryConfiguration(maxActiveJobs = 0) },
      { ServiceTaskDeliveryConfiguration(retryTimeout = Duration.ofSeconds(-1)) },
      { ServiceTaskDeliveryConfiguration(unmatchedMaxBackoff = Duration.ofMillis(1_999)) },
      { ServiceTaskDeliveryConfiguration(shutdownGrace = Duration.ofSeconds(-1)) },
      { ServiceTaskDeliveryConfiguration(lockTime = Duration.ofDays(366)) },
      { ServiceTaskDeliveryConfiguration(maxLockTime = Duration.ofSeconds(Long.MAX_VALUE)) },
      { ServiceTaskDeliveryConfiguration(shutdownGrace = Duration.ofSeconds(Long.MAX_VALUE)) },
    ).forEach { assertThatIllegalArgumentException().isThrownBy { it() } }
  }
}
