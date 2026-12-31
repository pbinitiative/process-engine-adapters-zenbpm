/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.failure
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.CLIENT_ID
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.gone
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.job
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.jobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.unavailable
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.refused
import org.pbinitiative.zenbpm.processengineapi.adapter.within
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger

internal class ZenBpmServiceTaskCompletionApiImplTest {

  private val underTest = DeliveryUnderTest(ServiceTaskDeliveryConfiguration(handlerThreads = 1)).start()
  private val api = underTest.completion
  private val client = underTest.client
  private val answer = CountDownLatch(1)

  @AfterEach
  fun close() {
    answer.countDown()
    underTest.close()
  }

  private fun delivered(tasks: Tasks = Tasks()): Tasks {
    underTest.subscribe(tasks)
    underTest.push(job(1))
    tasks.await()
    return tasks
  }

  // Complete

  @Test
  fun `a completion is one call with the payload, and the task ends before the future does`() {
    val begun = CountDownLatch(1)
    whenever(client.completeJob(any(), any())).doAnswer { begun.await() }
    var future = CompletableFuture<Any>()
    val doneAtTheEnd = mutableListOf<Boolean>()
    val tasks = Tasks()
    val handle = underTest.subscribe(tasks) as TaskSubscriptionHandle
    underTest.repository.deleteTaskSubscription(handle)
    underTest.repository.createTaskSubscription(handle.copy(termination = {
      doneAtTheEnd += future.isDone
      tasks.terminations.accept(it)
    }))
    underTest.push(job(1))
    tasks.await()

    @Suppress("UNCHECKED_CAST")
    future = api.completeTask(CompleteTaskCmd("1", mapOf("result" to null))) as CompletableFuture<Any>
    begun.countDown()
    future.within()

    verify(client).completeJob(1, mapOf("result" to null))
    verify(client, never()).setVariables(any(), any())
    assertThat(doneAtTheEnd).containsExactly(false)
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
    // What the application learned with the delivery, it can use at the end.
    assertThat(tasks.ended.single().meta["activityId"]).isEqualTo("task")
    assertThat(underTest.repository.getActiveSubscriptionForTask("1")).isNull()
    assertThat(underTest.openDeliveries[1]).isNull()
  }

  @Test
  fun `a job that does not wait any more fails the future and ends the task`() {
    whenever(client.completeJob(any(), any())).doThrow(gone())
    val tasks = delivered()

    assertThat(api.completeTask(CompleteTaskCmd("1")).failure()).isInstanceOf(ZenBpmException.Gone::class.java)

    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.DELETE)
  }

  @Test
  fun `a completion the engine did not take leaves the task open, and it can be completed again`() {
    doThrow(ZenBpmException.Permanent("no", "POST", "/", 400)).doNothing().whenever(client).completeJob(any(), any())
    val tasks = delivered()

    assertThat(api.completeTask(CompleteTaskCmd("1")).failure()).isInstanceOf(ZenBpmException.Permanent::class.java)
    verify(client, never()).job(any())
    assertThat(tasks.ended).isEmpty()
    assertThat(underTest.openDeliveries[1]).isNotNull()

    api.completeTask(CompleteTaskCmd("1")).within()
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @ParameterizedTest
  @EnumSource(JobState::class)
  fun `after an answer 500 the job tells whether the task has ended`(state: JobState) {
    whenever(client.completeJob(any(), any())).doThrow(ZenBpmException.Permanent("the next step failed", "POST", "/", 500))
    whenever(client.job(1)).doReturn(jobRef(1, state))
    val tasks = delivered()

    val failure = api.completeTask(CompleteTaskCmd("1")).failure()

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("the next step failed")
    when (state) {
      JobState.COMPLETED -> assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE).also { assertThat(failure).hasMessageContaining("completed all the same") }
      JobState.TERMINATED, JobState.FAILED -> assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.DELETE)
      JobState.ACTIVE, JobState.UNKNOWN -> assertThat(tasks.ended).isEmpty()
    }
  }

  /** The engine releases the lock only when it has accepted or refused a command. */
  @Test
  fun `a task that ended behind an answer 500 holds its slot`() {
    whenever(client.completeJob(any(), any())).doThrow(ZenBpmException.Permanent("the next step failed", "POST", "/", 500))
    whenever(client.job(1)).doReturn(jobRef(1, JobState.COMPLETED))
    val tasks = delivered()
    eventually { underTest.told.last().endsWith(" 33") }

    api.completeTask(CompleteTaskCmd("1")).failure()

    assertThat(tasks.ended).hasSize(1)
    Thread.sleep(500)
    assertThat(underTest.told.last()).endsWith(" 33")
  }

  @Test
  fun `after an answer 500 a job that cannot be read leaves the task open`() {
    whenever(client.completeJob(any(), any())).doThrow(ZenBpmException.Permanent("no", "POST", "/", 500))
    whenever(client.job(1)).doThrow(unavailable())
    val tasks = delivered()

    assertThat(api.completeTask(CompleteTaskCmd("1")).failure()).isInstanceOf(ZenBpmException.Permanent::class.java)

    assertThat(tasks.ended).isEmpty()
  }

  @Test
  fun `a task of another application instance is completed, and nobody is told of its end`() {
    val tasks = delivered()

    api.completeTask(CompleteTaskCmd("2")).within()

    verify(client).completeJob(2, emptyMap())
    assertThat(tasks.ended).isEmpty()
    assertThat(underTest.openDeliveries[1]).isNotNull()
  }

  @Test
  fun `a task id that is no job key is refused by the call`() {
    assertThatThrownBy { api.completeTask(CompleteTaskCmd("task-1")) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("task-1")

    verify(client, never()).completeJob(any(), any())
  }

  @Test
  fun `a completion that is repeated asks for its payload once`() {
    doThrow(unavailable()).doNothing().whenever(client).completeJob(any(), any())
    delivered()
    val asked = AtomicInteger()

    api.completeTask(CompleteTaskCmd("1", PayloadSupplier { mapOf("asked" to asked.incrementAndGet()) })).within()

    verify(client, times(2)).completeJob(1, mapOf("asked" to 1))
  }

  /** A handler may do its work in there, and tell by an exception how the task is to end. */
  @Test
  fun `what a payload supplier throws is thrown by the call, on the thread of the caller, and does not decide about the task`() {
    val failing = FailingSupplier()
    val thrown = CopyOnWriteArrayList<Throwable?>()
    val callers = CopyOnWriteArrayList<Thread>()
    val tasks = Tasks {
      callers += Thread.currentThread()
      thrown += runCatching { api.completeTask(CompleteTaskCmd(it.taskId, failing)) }.exceptionOrNull()
      thrown += runCatching { api.completeTaskByError(CompleteTaskByErrorCmd(it.taskId, "code", null, failing)) }.exceptionOrNull()
      error("no money")
    }

    delivered(tasks)

    // The handler's own failure does not wait for a command that never was.
    assertThat(underTest.awaitFailure().message).contains("no money")
    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    assertThat(underTest.failures).hasSize(1)
    verify(client, never()).completeJob(any(), any())
    assertThat(thrown).containsExactly(failing.thrown, failing.thrown)
    assertThat(failing.askedOn).hasSize(2).containsOnly(callers.single())
    assertThat(underTest.openDeliveries.calls.awaitNone(Duration.ZERO)).isZero()
  }

  /** The work in the supplier belongs to the delivery it began with. The engine refuses its error by the token, as it does for a handler that is late. */
  @Test
  fun `an error whose supplier outlasts the delivery is sent in the name of that one, and leaves the next one alone`() {
    whenever(client.failJob(any(), any())).doAnswer {
      underTest.failures += it.getArgument<Long>(0) to it.getArgument<JobFailure>(1)
      throw gone()
    }
    whenever(client.job(1)).doReturn(jobRef(1))
    val tasks = delivered()

    val future = api.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null, PayloadSupplier {
      underTest.push(job(1, attempt = 2, token = 2))
      tasks.await(2)
      mapOf("attempt" to 1)
    }))

    assertThat(future.failure()).isInstanceOf(ZenBpmException.Gone::class.java).hasMessageContaining("another delivery of it is the current one")
    assertThat(underTest.failures.single().second.deliveryToken).isEqualTo(1)
    assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.DELETE)
    assertThat(underTest.openDeliveries[1]?.token).isEqualTo(2)
    assertThat(underTest.openDeliveries.calls.awaitNone(Duration.ZERO)).isZero()
  }

  @Test
  fun `a payload that is changed after the call is sent as it was`() {
    val waiting = CopyOnWriteArrayList<Runnable>()
    val later = ZenBpmServiceTaskCompletionApiImpl(EngineCommands(client, ZenBpmCommandRetry(Duration.ofMillis(300)), waiting::add), underTest.openDeliveries)
    val payload = mutableMapOf("a" to 1)

    later.completeTask(CompleteTaskCmd("1", PayloadSupplier { payload }))
    later.completeTaskByError(CompleteTaskByErrorCmd("2", "code", null, PayloadSupplier { payload }))
    payload.clear()
    waiting.forEach(Runnable::run)

    verify(client).completeJob(1, mapOf("a" to 1))
    assertThat(underTest.failures.single().second.variables).isEqualTo(mapOf("a" to 1))
  }

  @Test
  fun `a termination handler that throws does not fail the completion`() {
    val tasks = Tasks()
    val handle = underTest.subscribe(tasks) as TaskSubscriptionHandle
    underTest.repository.deleteTaskSubscription(handle)
    underTest.repository.createTaskSubscription(handle.copy(termination = { throw StackOverflowError() }))
    underTest.push(job(1))
    tasks.await()

    val log = logged { api.completeTask(CompleteTaskCmd("1")).within() }

    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-104")
  }

  // BPMN error

  @Test
  fun `a BPMN error is a failure with its code and the payload, in the name of the delivery`() {
    val tasks = delivered()

    api.completeTaskByError(CompleteTaskByErrorCmd("1", "out-of-stock", "none left", mapOf("missing" to 2))).within()

    assertThat(underTest.failures.single()).isEqualTo(
      1L to JobFailure("none left", errorCode = "out-of-stock", variables = mapOf("missing" to 2), clientId = CLIENT_ID, deliveryToken = 1)
    )
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @Test
  fun `a BPMN error needs a code and no message`() {
    delivered()

    assertThatThrownBy { api.completeTaskByError(CompleteTaskByErrorCmd("1", " ", null)) }.isInstanceOf(IllegalArgumentException::class.java)
    assertThat(underTest.failures).isEmpty()
    api.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null)).within()

    assertThat(underTest.failures.single().second.message).isEqualTo("Unknown error")
  }

  /** The engine answers the repeat of a failure it has recorded for this delivery as accepted. */
  @ParameterizedTest
  @EnumSource(JobState::class)
  fun `an error answered 500 has ended the task when its job has ended and the engine knows the error`(state: JobState) {
    doThrow(ZenBpmException.Permanent("the next step failed", "POST", "/", 500)).doNothing().whenever(client).failJob(any(), any())
    whenever(client.job(1)).doReturn(jobRef(1, state))
    val tasks = delivered()

    val failure = api.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null)).failure()

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("the next step failed")
    when (state) {
      JobState.ACTIVE, JobState.UNKNOWN -> assertThat(tasks.ended).isEmpty().also { verify(client, times(1)).failJob(any(), any()) }
      else -> assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE).also { assertThat(failure).hasMessageContaining("as it was asked for") }
    }
  }

  /** The instance was cancelled meanwhile, and the error never reached the job. */
  @ParameterizedTest
  @CsvSource("TERMINATED, 409, delete", "TERMINATED, 500, delete", "FAILED, 409, delete", "COMPLETED, 409, complete")
  fun `an error answered 500 that the engine does not know did not end the task`(state: JobState, repeated: Int, reason: String) {
    doThrow(ZenBpmException.Permanent("too large", "POST", "/", 500))
      .doThrow(if (repeated == 409) gone() else ZenBpmException.Permanent("too large", "POST", "/", 500))
      .whenever(client).failJob(any(), any())
    whenever(client.job(1)).doReturn(jobRef(1, state))
    val tasks = delivered()
    eventually { underTest.told.last().endsWith(" 33") }

    val failure = api.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null)).failure()

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining("too large").message().doesNotContain("as it was asked for")
    assertThat(tasks.ended.single().reason).isEqualTo(reason)
    // A refusal frees the lock of a job that has ended, and nothing else does.
    Thread.sleep(500)
    assertThat(underTest.told.last()).endsWith(if (repeated == 409) " 32" else " 33")
  }

  /** Without the name of a delivery the engine cannot tell a repeat from a second failure. */
  @Test
  fun `an error answered 500 is not sent again for a task that is not open here`() {
    whenever(client.failJob(any(), any())).doThrow(ZenBpmException.Permanent("the next step failed", "POST", "/", 500))
    whenever(client.job(1)).doReturn(jobRef(1, JobState.TERMINATED))

    assertThat(api.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null)).failure()).hasMessageContaining("The task has ended")

    verify(client, times(1)).failJob(any(), any())
  }

  @Test
  fun `an error the engine refuses leaves the task open`() {
    whenever(client.failJob(any(), any())).doThrow(ZenBpmException.Permanent("a listener has no error", "POST", "/", 400))
    val tasks = delivered()

    assertThat(api.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null)).failure()).isInstanceOf(ZenBpmException.Permanent::class.java)

    assertThat(tasks.ended).isEmpty()
    assertThat(underTest.openDeliveries[1]).isNotNull()
  }

  // Fail

  @Test
  fun `a failure without a count and a pause leaves both to the engine, and has its details behind the reason`() {
    val tasks = delivered()

    api.failTask(FailTaskCmd("1", "no money", "account 4711")).within()

    assertThat(underTest.failures.single()).isEqualTo(1L to JobFailure("no money: account 4711", clientId = CLIENT_ID, deliveryToken = 1))
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @Test
  fun `what the command says wins over the configured pause`() {
    val configured = ZenBpmServiceTaskCompletionApiImpl(underTest.commands, underTest.openDeliveries, Duration.ofSeconds(7))

    configured.failTask(FailTaskCmd("1", "a", null)).within()
    configured.failTask(FailTaskCmd("1", "b", null, 0, Duration.ZERO)).within()

    assertThat(underTest.failures.map { it.second })
      .containsExactly(JobFailure("a", retryBackoff = Duration.ofSeconds(7)), JobFailure("b", retries = 0, retryBackoff = Duration.ZERO))
  }

  @Test
  fun `a negative number of retries or pause is refused by the call, and does not decide about the task`() {
    val refused = CopyOnWriteArrayList<Throwable?>()
    val tasks = Tasks {
      listOf(FailTaskCmd(it.taskId, "a", null, -1, null), FailTaskCmd(it.taskId, "a", null, 1, Duration.ofSeconds(-1))).forEach { command ->
        refused += runCatching { api.failTask(command) }.exceptionOrNull()
      }
      error("no money")
    }

    delivered(tasks)

    // The handler's own failure does not wait for a command that never was.
    assertThat(underTest.awaitFailure().message).contains("no money")
    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    assertThat(refused).hasSize(2).allMatch { it is IllegalArgumentException }
    assertThat(underTest.failures).hasSize(1)
  }

  @ParameterizedTest
  @EnumSource(JobState::class)
  fun `a failure refused with 409 ends the task only when its job has ended`(state: JobState) {
    whenever(client.failJob(any(), any())).doThrow(gone())
    whenever(client.job(1)).doReturn(jobRef(1, state))
    val tasks = delivered()

    assertThat(api.failTask(FailTaskCmd("1", "a", null)).failure()).isInstanceOf(ZenBpmException.Gone::class.java)

    when (state) {
      JobState.ACTIVE, JobState.UNKNOWN -> assertThat(tasks.ended).isEmpty()
      JobState.COMPLETED -> assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
      else -> assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.DELETE)
    }
  }

  @Test
  fun `a failure of a job the engine does not know ends the task`() {
    whenever(client.failJob(any(), any())).doThrow(gone(404))
    val tasks = delivered()

    assertThat(api.failTask(FailTaskCmd("1", "a", null)).failure()).isInstanceOf(ZenBpmException.Gone::class.java)

    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.DELETE)
    verify(client, never()).job(any())
  }

  /** The stream broke and is back, and the engine hands the job out again just before the failure arrives. */
  @Test
  fun `a failure that is refused because the task was renewed is sent again in the name of the repeat`() {
    whenever(client.failJob(any(), any())).doAnswer {
      val failure = it.getArgument<JobFailure>(1)
      if (failure.deliveryToken == 1L) {
        underTest.push(job(1, token = 2))
        throw gone()
      }
      underTest.failures += 1L to failure
    }
    val tasks = delivered()

    api.failTask(FailTaskCmd("1", "a", null)).within()

    assertThat(underTest.failures.single().second.deliveryToken).isEqualTo(2)
    assertThat(tasks.all).hasSize(1)
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  /** The stream is back a moment later than the answer. */
  @Test
  fun `a failure is sent again as well when the task is renewed only after the refusal`() {
    whenever(client.failJob(any(), any())).doAnswer {
      val failure = it.getArgument<JobFailure>(1)
      if (failure.deliveryToken == 1L) throw gone()
      underTest.failures += 1L to failure
    }
    val reads = AtomicInteger()
    whenever(client.job(1)).doAnswer {
      if (reads.incrementAndGet() == 1) underTest.push(job(1, token = 2))
      jobRef(1)
    }
    val tasks = delivered()

    api.failTask(FailTaskCmd("1", "a", null)).within()

    assertThat(underTest.failures.single().second.deliveryToken).isEqualTo(2)
    // Nothing is waited for once the repeat is there.
    assertThat(reads.get()).isEqualTo(1)
    assertThat(tasks.all).hasSize(1)
    assertThat(tasks.ended.single().reason).isEqualTo(TaskInformation.COMPLETE)
  }

  @Test
  fun `a refused failure whose job cannot be read says so, and leaves the task open`() {
    whenever(client.failJob(any(), any())).doThrow(gone())
    whenever(client.job(1)).doThrow(unavailable())
    val tasks = delivered()

    assertThat(api.failTask(FailTaskCmd("1", "a", null)).failure()).isInstanceOf(ZenBpmException.Gone::class.java).message().doesNotContain("still active")

    assertThat(tasks.ended).isEmpty()
  }

  /** Without a pause the engine may push the next attempt before it has answered the failure. */
  @ParameterizedTest
  @CsvSource("true, complete", "false, delete")
  fun `the next attempt overtakes the answer to a failure, and that answer decides how the attempt before it ended`(accepted: Boolean, reason: String) {
    val pushed = CountDownLatch(1)
    whenever(client.failJob(any(), any())).doAnswer {
      underTest.push(job(1, attempt = 2, retries = 2, token = 2))
      pushed.countDown()
      answer.await()
      // Somebody else failed the job.
      if (!accepted) throw gone()
    }
    whenever(client.job(1)).doReturn(jobRef(1))
    val tasks = delivered()

    val future = api.failTask(FailTaskCmd("1", "a", null))
    pushed.await()
    Thread.sleep(200)
    assertThat(tasks.ended).isEmpty()
    assertThat(tasks.all).hasSize(1)
    answer.countDown()

    if (accepted) future.within() else assertThat(future.failure()).isInstanceOf(ZenBpmException.Gone::class.java)
    assertThat(tasks.ended.single().reason).isEqualTo(reason)
    assertThat(tasks.await(2).information.meta["retries"]).isEqualTo("2")
    assertThat(tasks.ended).hasSize(1)
    assertThat(underTest.openDeliveries[1]).isNotNull()
    assertThat(underTest.repository.getActiveSubscriptionForTask("1")).isNotNull()
    verify(client, times(1)).failJob(any(), any())
  }

  @Test
  fun `the future of a failure waits for the termination handler also when the next attempt came first`() {
    whenever(client.failJob(any(), any())).doAnswer { underTest.push(job(1, attempt = 2, token = 2)) }
    val terminating = CountDownLatch(1)
    val handle = underTest.subscribe(Tasks()) as TaskSubscriptionHandle
    underTest.repository.deleteTaskSubscription(handle)
    underTest.repository.createTaskSubscription(handle.copy(termination = {
      terminating.countDown()
      answer.await()
    }))
    underTest.push(job(1))
    eventually { underTest.repository.getActiveSubscriptionForTask("1") != null }

    val future = api.failTask(FailTaskCmd("1", "a", null))
    terminating.await()
    Thread.sleep(200)

    assertThat(future).isNotDone()
    answer.countDown()
    future.within()
  }

  // A handler and its own command

  @Test
  fun `a handler may wait for its own completion, and what it throws after that changes nothing`() {
    val tasks = Tasks {
      api.completeTask(CompleteTaskCmd(it.taskId)).within()
      error("too late")
    }
    val log = logged {
      delivered(tasks)
      underTest.push(job(2))
      tasks.await(2)
      eventually { tasks.ended.size == 2 }
      underTest.close()
    }

    assertThat(tasks.ended.map { it.reason }).containsOnly(TaskInformation.COMPLETE)
    assertThat(underTest.failures).isEmpty()
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-116")
  }

  @Test
  fun `a handler that throws while its completion is under way does not fail the task when the engine takes that`() {
    whenever(client.completeJob(any(), any())).doAnswer { answer.await() }
    val tasks = Tasks {
      api.completeTask(CompleteTaskCmd(it.taskId))
      error("careless")
    }

    val log = logged {
      delivered(tasks)
      // The only thread has done with the first handler when it calls the next one.
      val next = Tasks()
      underTest.subscribe(next, jobType = "next")
      underTest.push(job(2, type = "next"))
      next.await()
    }
    answer.countDown()

    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.COMPLETE)
    Thread.sleep(200)
    assertThat(underTest.failures).isEmpty()
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-117")
  }

  @Test
  fun `a handler that throws while its completion is under way fails the task when the engine does not take that`() {
    whenever(client.completeJob(any(), any())).doAnswer {
      answer.await()
      throw ZenBpmException.Permanent("no", "POST", "/", 400)
    }
    val futures = mutableListOf<CompletableFuture<*>>()
    val tasks = Tasks {
      futures += api.completeTask(CompleteTaskCmd(it.taskId))
      futures += api.completeTask(CompleteTaskCmd(it.taskId))
      error("careless")
    }
    val log = logged {
      delivered(tasks)
      val next = Tasks()
      underTest.subscribe(next, jobType = "next")
      underTest.push(job(2, type = "next"))
      next.await()
    }
    assertThat(underTest.failures).isEmpty()

    answer.countDown()

    assertThat(underTest.awaitFailure().message).contains("careless")
    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.DELETE)
    futures.forEach { assertThat(it.failure()).isInstanceOf(ZenBpmException.Permanent::class.java) }
    Thread.sleep(200)
    assertThat(underTest.failures).hasSize(1)
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-117")
  }

  /** The failure of the handler is on its way first, and is refused because the completion was faster at the engine. */
  @ParameterizedTest
  @CsvSource("true, complete", "false, delete")
  fun `a completion that is sent while the handler's failure is under way decides`(accepted: Boolean, reason: String) {
    val (failing, refused) = List(2) { CountDownLatch(1) }
    whenever(client.failJob(any(), any())).doAnswer {
      failing.countDown()
      refused.await()
      throw gone()
    }
    whenever(client.completeJob(any(), any())).doAnswer {
      answer.await()
      if (!accepted) throw gone()
    }
    val tasks = delivered(Tasks { error("no") })
    failing.await()

    val future = api.completeTask(CompleteTaskCmd("1"))
    refused.countDown()
    Thread.sleep(200)
    assertThat(tasks.ended).isEmpty()
    answer.countDown()

    if (accepted) future.within() else future.failure()
    assertThat(tasks.ended.single().reason).isEqualTo(reason)
    assertThat(underTest.openDeliveries[1]).isNull()
  }

  @Test
  fun `of two completions that are under way when the handler throws, the last one decides`() {
    val refused = CountDownLatch(1)
    whenever(client.completeJob(any(), any())).doAnswer {
      if (it.getArgument<Map<String, Any?>>(1).isNotEmpty()) return@doAnswer answer.await()
      refused.await()
      throw ZenBpmException.Permanent("no", "POST", "/", 400)
    }
    val futures = CopyOnWriteArrayList<CompletableFuture<*>>()
    val tasks = Tasks {
      futures += api.completeTask(CompleteTaskCmd(it.taskId))
      futures += api.completeTask(CompleteTaskCmd(it.taskId, mapOf("paid" to true)))
      error("careless")
    }
    val log = logged {
      delivered(tasks)
      val next = Tasks()
      underTest.subscribe(next, jobType = "next")
      underTest.push(job(2, type = "next"))
      next.await()
    }
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-117")

    refused.countDown()
    futures[0].failure()
    Thread.sleep(200)
    assertThat(underTest.failures).isEmpty()
    answer.countDown()

    assertThat(tasks.awaitEnd().reason).isEqualTo(TaskInformation.COMPLETE)
    assertThat(underTest.failures).isEmpty()
  }

  /** A completion that never ran must not leave the task waiting for its answer. */
  @Test
  fun `a completion that never begins does not decide about the task`() {
    val refusing = ZenBpmServiceTaskCompletionApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { throw RejectedExecutionException() }, underTest.openDeliveries)
    val queued = mutableListOf<Runnable>()
    val slow = ZenBpmServiceTaskCompletionApiImpl(EngineCommands(client, ZenBpmCommandRetry(), queued::add), underTest.openDeliveries)
    val tasks = Tasks {
      assertThat(refusing.completeTask(CompleteTaskCmd(it.taskId)).failure()).isInstanceOf(RejectedExecutionException::class.java)
      slow.completeTask(CompleteTaskCmd(it.taskId)).cancel(false)
      queued.forEach(Runnable::run)
      error("no money")
    }

    delivered(tasks)

    assertThat(underTest.awaitFailure().message).contains("no money")
    verify(client, never()).completeJob(any(), any())
  }

  @Test
  fun `a task that is completed before its handler was called does not reach the handler`() {
    val busy = Tasks { answer.await() }
    val tasks = Tasks()
    underTest.subscribe(busy, jobType = "busy")
    underTest.push(job(2, type = "busy"))
    busy.await()
    underTest.subscribe(tasks)
    underTest.push(job(1))

    api.completeTask(CompleteTaskCmd("1")).within()
    answer.countDown()

    underTest.push(job(3))
    assertThat(tasks.await().taskId).isEqualTo("3")
    assertThat(tasks.ended).isEmpty()
  }

  // Two commands for one task

  @ParameterizedTest
  @CsvSource("true, false", "false, false", "true, true", "false, true")
  fun `a command that comes too late leaves the end to the one that made it`(isError: Boolean, cameAgain: Boolean) {
    val (begun, lateBegun, late) = List(3) { CountDownLatch(1) }
    whenever(client.failJob(any(), any())).doAnswer { begun.countDown(); answer.await() }
    whenever(client.completeJob(any(), any())).doAnswer { lateBegun.countDown(); late.await(); throw gone(409) }
    whenever(client.job(1)).doReturn(jobRef(1, JobState.FAILED))
    val tasks = delivered()

    val first = if (isError) api.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null)) else api.failTask(FailTaskCmd("1", "no", null))
    begun.await()
    val second = api.completeTask(CompleteTaskCmd("1"))
    lateBegun.await()
    if (cameAgain) underTest.push(job(1, attempt = 2, token = 2))
    late.countDown()
    assertThat(second.failure()).isInstanceOf(ZenBpmException.Gone::class.java)
    assertThat(tasks.ended).isEmpty()
    answer.countDown()
    first.within()

    assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.COMPLETE)
  }

  @Test
  fun `when all commands come too late, the last one tells the end`() {
    val gates = List(2) { CountDownLatch(1) }
    val asked = AtomicInteger()
    whenever(client.completeJob(any(), any())).doAnswer { gates[asked.getAndIncrement()].await(); throw gone(409) }
    val tasks = delivered()

    val futures = List(2) { api.completeTask(CompleteTaskCmd("1")).also { _ -> eventually { asked.get() == it + 1 } } }
    gates[0].countDown()
    futures[0].failure()
    assertThat(tasks.ended).isEmpty()
    gates[1].countDown()
    futures[1].failure()

    assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.DELETE)
  }

  // A completion whose work outlasts its delivery

  @ParameterizedTest
  @CsvSource("false", "true")
  fun `a completion whose work outlasts the delivery ends the one that is open by then`(laterStepFails: Boolean) {
    if (laterStepFails) {
      whenever(client.completeJob(any(), any())).doThrow(refused(path = "/v1/jobs/1/complete"))
      whenever(client.job(1)).doReturn(jobRef(1, JobState.COMPLETED))
    }
    val tasks = delivered()

    val future = api.completeTask(CompleteTaskCmd("1", PayloadSupplier {
      underTest.push(job(1, attempt = 2, token = 2))
      tasks.await(2)
      emptyMap()
    }))

    if (laterStepFails) assertThat(future.failure()).hasMessageContaining("completed all the same") else future.within()
    assertThat(tasks.ended.map { it.reason }).containsExactly(TaskInformation.DELETE, TaskInformation.COMPLETE)
    assertThat(underTest.openDeliveries[1]).isNull()
    assertThat(underTest.repository.getActiveSubscriptionForTask("1")).isNull()
  }
}
