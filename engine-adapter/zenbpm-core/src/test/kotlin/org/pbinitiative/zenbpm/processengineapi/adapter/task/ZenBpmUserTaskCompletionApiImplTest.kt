/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.UnassignTaskCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doNothing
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
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.refused
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.userTask
import org.pbinitiative.zenbpm.processengineapi.adapter.within
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** What the commands, the look and lists that are old when they arrive make of a task between them. */
@Timeout(60)
internal class ZenBpmUserTaskCompletionApiImplTest {

  private val engine = ListedTasks()
  private val application = UserTaskApplication(engine.commands, "user-task-type")
  private val client = engine.client

  /** What the application noticed, in its order. */
  private val events = CopyOnWriteArrayList<String>()

  @AfterEach
  fun close() {
    application.close()
    engine.close()
  }

  private fun complete(id: Long = 1): CompletableFuture<Empty> = application.completion.completeTask(CompleteTaskCmd("$id"))

  private fun delivered(then: (HandledTask) -> Unit = {}): Tasks {
    engine.pages = listOf(listOf(userTask(1)))
    val tasks = Tasks(then)
    val handle = application.subscribe(tasks) as TaskSubscriptionHandle
    application.repository.deleteTaskSubscription(handle)
    application.repository.createTaskSubscription(handle.copy(termination = { tasks.terminations.accept(it); events += "terminated ${it.reason}" }))
    application.look()
    assertThat(tasks.all).hasSize(1)
    return tasks
  }

  private fun lookAt(vararg states: Pair<Long, JobState>) {
    engine.pages = listOf(states.filter { it.second == JobState.ACTIVE }.map { userTask(it.first) })
    engine.job = { key -> states.toMap()[key]?.let { userTask(key, state = it) } }
    application.look()
  }

  @Test
  fun `a completion is one call with the payload, and the task ends before the future does`() {
    val answer = CountDownLatch(1)
    whenever(client.completeJob(any(), any())).doAnswer { answer.await() }
    val tasks = delivered()
    engine.requests.clear()

    val future = application.completion.completeTask(CompleteTaskCmd("1", mapOf("result" to null)))
    val done = future.thenRun { events += "completed" }
    answer.countDown()
    done.within()

    verify(client).completeJob(1, mapOf("result" to null))
    assertThat(engine.requests).isEmpty()
    assertThat(events).containsExactly("terminated complete", "completed")
    assertThat(tasks.ended.single().meta["activityId"]).isEqualTo("task")
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isNull()
  }

  @Test
  fun `the looks after a completion neither end the task again nor deliver it from an old list`() {
    val tasks = delivered()
    val old = engine.pages

    complete().within()
    application.ahead = Duration.ofMinutes(1)
    engine.pages = old
    application.look(2)
    engine.requests.clear()
    engine.pages = listOf(emptyList())
    application.look(2)

    assertThat(tasks.all).hasSize(1)
    assertThat(tasks.ended).hasSize(1)
    assertThat(engine.requests).containsOnly("list 1")
    assertThat(application.openTasks.isEmpty).isTrue()
  }

  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `a list that was made before the task ended does not count, whether it has the task or not`(listed: Boolean) {
    val tasks = delivered()
    val old = if (listed) engine.pages.single() else emptyList()
    // An end that is not final, so that a later list would be believed.
    whenever(client.completeJob(any(), any())).doThrow(gone(404))
    engine.list = { _, _ -> complete().failure(); application.ahead = Duration.ofMinutes(1); old }
    engine.requests.clear()

    application.look()
    assertThat(engine.requests).containsExactly("list 1")
    assertThat(tasks.all).hasSize(1)

    engine.list = { _, _ -> emptyList() }
    application.look()
    assertThat(application.openTasks.isEmpty).isFalse()
    application.look()
    assertThat(application.openTasks.isEmpty).isTrue()
  }

  @Test
  fun `a handler may wait for its own completion, and hears of the end after it has returned`() {
    val tasks = delivered {
      complete().within()
      events += "completed"
      Thread.sleep(50)
      events += "returned"
    }

    assertThat(events).containsExactly("completed", "returned", "terminated complete")
    assertThat(tasks.ended).hasSize(1)
    lookAt()
    assertThat(tasks.ended).hasSize(1)
  }

  @Test
  fun `a completion on another thread does not overtake the handler, and does not wait for it`() {
    val running = CountDownLatch(1)
    val completed = CountDownLatch(1)
    val command = thread {
      running.await()
      complete().within()
      events += "completed"
      completed.countDown()
    }

    delivered { running.countDown(); completed.await(); events += "returned" }
    command.join()

    assertThat(events).containsExactly("completed", "returned", "terminated complete")
  }

  @Test
  fun `a handler that completes its task and then throws gets it no more, and hears of the end`() {
    lateinit var tasks: Tasks
    val log = logged { tasks = delivered { complete().within(); error("too late") } }
    application.look(3)

    assertThat(log).contains("ZENBPM-145").doesNotContain("ZENBPM-139")
    assertThat(tasks.all).hasSize(1)
    assertThat(events).containsExactly("terminated complete")
  }

  /** While its restriction is looked up, or while its payload is read. */
  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `a task that is completed while its delivery is prepared is not delivered, and nobody is told`(restricted: Boolean) {
    engine.pages = listOf(listOf(userTask(1)))
    val tasks = Tasks().also { application.subscribe(it, restrictions = if (restricted) mapOf("processInstanceId" to "1001") else emptyMap()) }
    engine.instance = { complete().within(); DeliveryUnderTest.instanceRef(it) }

    application.look(3)

    assertThat(tasks.all).isEmpty()
    assertThat(tasks.ended).isEmpty()
    assertThat(engine.requests.filter { it == "instance 1001" }).hasSize(1)
  }

  @ParameterizedTest
  @CsvSource("404, , delete", "409, COMPLETED, complete", "409, TERMINATED, delete", "409, FAILED, delete", "409, ACTIVE, delete", "409, , delete")
  fun `a task that does not wait any more fails the future and ends`(status: Int, state: JobState?, reason: String) {
    val tasks = delivered()
    whenever(client.completeJob(any(), any())).doThrow(gone(status))
    engine.job = { key -> state?.let { userTask(key, state = it) } }

    assertThat(complete().failure()).isInstanceOf(ZenBpmException.Gone::class.java)

    assertThat(tasks.ended.single().reason).isEqualTo(reason)
  }

  @ParameterizedTest
  @CsvSource("COMPLETED, complete, is completed", "TERMINATED, delete, has ended", "FAILED, delete, has ended")
  fun `an answer that a later step failed is taken for the end when the job says so`(state: JobState, reason: String, text: String) {
    val tasks = delivered()
    whenever(client.completeJob(any(), any())).doThrow(refused(path = "/v1/jobs/1/complete"))
    engine.job = { userTask(it, state = state) }

    assertThat(complete().failure()).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining(text)

    assertThat(tasks.ended.single().reason).isEqualTo(reason)
  }

  @ParameterizedTest
  @CsvSource("500, ACTIVE", "500, UNKNOWN", "500, ", "400, COMPLETED")
  fun `a completion the engine did not take leaves the task open, and it can be completed again`(status: Int, state: JobState?) {
    val tasks = delivered()
    doThrow(refused(status)).doNothing().whenever(client).completeJob(any(), any())
    engine.job = { key -> state?.let { userTask(key, state = it) } }

    assertThat(complete().failure()).isInstanceOf(ZenBpmException.Permanent::class.java)
    assertThat(tasks.ended).isEmpty()
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isNotNull

    complete().within()
    assertThat(tasks.ended.single().reason).isEqualTo("complete")
  }

  @Test
  fun `the job of anything but a user task is refused, and nothing is sent for it`() {
    engine.pages = listOf(listOf(userTask(1, elementType = "SERVICE_TASK"), userTask(2).copy(listenerEventType = "end")))

    assertThat(complete(1).failure()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContainingAll("'1'", "no user task")
    assertThat(complete(2).failure()).isInstanceOf(IllegalArgumentException::class.java)

    verify(client, never()).completeJob(any(), any())
  }

  @Test
  fun `a task the engine does not know is looked for a while, since a node may lag behind`() {
    engine.job = { key -> userTask(key).takeIf { key == 1L && engine.requests.count { it == "job 1" } > 2 } }

    complete(1).within()
    assertThat(complete(2).failure()).isInstanceOfSatisfying(ZenBpmException.Gone::class.java) { assertThat(it.status).isEqualTo(404) }

    verify(client, times(1)).completeJob(any(), any())
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "a", "1.5", "99999999999999999999"])
  fun `an id that is none of this engine is refused by the call`(id: String) {
    assertThatIllegalArgumentException().isThrownBy { application.completion.completeTask(CompleteTaskCmd(id)) }.withMessageContaining("'$id'")
  }

  @Test
  fun `a look leaves the end to a command that is under way`() {
    val tasks = delivered()
    val (begun, answer) = List(2) { CountDownLatch(1) }
    whenever(client.completeJob(any(), any())).doAnswer { begun.countDown(); answer.await() }
    val future = complete()
    begun.await()

    // As if somebody else had ended it, or this command in a way that looks like that.
    lookAt(1L to JobState.TERMINATED)
    assertThat(tasks.ended).isEmpty()
    answer.countDown()
    future.within()

    assertThat(events).containsExactly("terminated complete")
  }

  /** The engine has carried out the first command, and its answer is still on its way when another one learns that the task has ended. */
  @ParameterizedTest
  @CsvSource("true, completion", "true, modification", "false, completion", "false, modification")
  fun `a command that comes too late leaves the end to the one that made it`(watched: Boolean, late: String) {
    val tasks = if (watched) delivered() else Tasks().also {
      engine.pages = listOf(listOf(userTask(1)))
      application.repository.activateSubscriptionForTask("1", application.subscribe(it) as TaskSubscriptionHandle)
    }
    val (begun, answer) = List(2) { CountDownLatch(1) }
    whenever(client.failJob(any(), any())).doAnswer { begun.countDown(); answer.await() }
    whenever(client.completeJob(any(), any())).doThrow(gone(409))
    val first = endWithError()
    begun.await()
    engine.job = { userTask(it, state = JobState.FAILED) }

    repeat(2) {
      val second = if (late == "completion") complete() else application.modification.update(UnassignTaskCmd("1"))
      assertThat(second.failure()).isInstanceOf(ZenBpmException.Gone::class.java)
    }
    assertThat(tasks.ended).isEmpty()
    if (watched) {
      // Nor is the task delivered any more.
      engine.pages = listOf(listOf(userTask(1, "kermit")))
      application.look()
      assertThat(tasks.all).hasSize(1)
    }
    answer.countDown()
    first.within()

    assertThat(tasks.ended.single().reason).isEqualTo("complete")
  }

  @Test
  fun `when no command ended the task the last one tells what the others learned`() {
    val tasks = delivered()
    val (begun, answer) = List(2) { CountDownLatch(1) }
    whenever(client.failJob(any(), any())).doAnswer { begun.countDown(); answer.await(); throw refused(400) }
    whenever(client.completeJob(any(), any())).doThrow(gone(409))
    val first = endWithError()
    begun.await()
    engine.job = { userTask(it, state = JobState.TERMINATED) }

    complete().failure()
    assertThat(tasks.ended).isEmpty()
    answer.countDown()
    first.failure()

    assertThat(tasks.ended.single().reason).isEqualTo("delete")
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isNull()
    // Nothing holds the task any more, so the looks forget it.
    engine.pages = listOf(emptyList())
    application.look(3)
    assertThat(application.openTasks.isEmpty).isTrue()
  }

  @Test
  fun `a termination handler that still runs has the task to itself`() {
    engine.pages = listOf(listOf(userTask(1)))
    val (telling, told) = List(2) { CountDownLatch(1) }
    val tasks = Tasks()
    val handle = application.subscribe(tasks) as TaskSubscriptionHandle
    application.repository.deleteTaskSubscription(handle)
    application.repository.createTaskSubscription(handle.copy(termination = { telling.countDown(); told.await(); events += "terminated" }))
    application.look()
    whenever(client.completeJob(any(), any())).doThrow(gone(404))
    val future = complete()
    telling.await()
    application.ahead = Duration.ofMinutes(1)

    // The job is active again already.
    application.look(3)
    assertThat(tasks.all).hasSize(1)
    engine.pages = listOf(emptyList())
    application.look(3)
    assertThat(application.openTasks.isEmpty).isFalse()
    told.countDown()
    future.failure()

    engine.pages = listOf(listOf(userTask(1)))
    application.look()
    assertThat(tasks.all).hasSize(2)
  }

  // BPMN error

  private fun endWithError(id: Long = 1, code: String = "rejected", message: String? = null, payload: Map<String, Any?> = emptyMap()) =
    application.completion.completeTaskByError(CompleteTaskByErrorCmd("$id", code, message, payload))

  @Test
  fun `an error is one failure with its code, and ends the task before the future`() {
    val tasks = delivered()
    engine.requests.clear()

    endWithError(payload = mapOf("reason" to null)).thenRun { events += "completed" }.within()

    verify(client).failJob(1, JobFailure("Unknown error", errorCode = "rejected", variables = mapOf("reason" to null)))
    assertThat(engine.requests).isEmpty()
    assertThat(events).containsExactly("terminated complete", "completed")
    assertThat(tasks.ended).hasSize(1)
  }

  @Test
  fun `the message of an error is passed on`() {
    delivered()

    endWithError(message = "too expensive").within()

    verify(client).failJob(1, JobFailure("too expensive", errorCode = "rejected", variables = emptyMap()))
  }

  @ParameterizedTest
  @ValueSource(strings = ["", " "])
  fun `an error without a code is refused by the call`(code: String) {
    delivered()

    assertThatIllegalArgumentException().isThrownBy { endWithError(code = code) }.withMessageContaining("needs a code")

    verify(client, never()).failJob(any(), any())
  }

  @Test
  fun `what a payload supplier throws is thrown by the call, on the thread of the caller, and leaves the task as it is`() {
    val failing = FailingSupplier()
    val tasks = delivered()
    engine.requests.clear()

    val completion = runCatching { application.completion.completeTask(CompleteTaskCmd("1", failing)) }
    val error = runCatching { application.completion.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null, failing)) }

    assertThat(listOf(completion, error)).allMatch { it.exceptionOrNull() === failing.thrown }
    assertThat(failing.askedOn).hasSize(2).containsOnly(Thread.currentThread())
    assertThat(engine.requests).isEmpty()
    assertThat(tasks.ended).isEmpty()
    // No command is under way that a look would leave the end to.
    lookAt(1L to JobState.COMPLETED)
    assertThat(tasks.ended).hasSize(1)
  }

  @Test
  fun `a payload that is changed after the call is sent as it was, and is asked for once`() {
    val waiting = CopyOnWriteArrayList<Runnable>()
    val later = ZenBpmUserTaskCompletionApiImpl(EngineCommands(client, ZenBpmCommandRetry(Duration.ofMillis(300)), waiting::add), application.openTasks)
    val payload = mutableMapOf("a" to 0)
    val supplier = PayloadSupplier { payload.also { it.compute("a") { _, asked -> checkNotNull(asked) + 1 } } }
    delivered()

    later.completeTaskByError(CompleteTaskByErrorCmd("1", "code", null, supplier))
    later.completeTask(CompleteTaskCmd("1", supplier))
    payload.clear()
    waiting.forEach(Runnable::run)

    verify(client).failJob(1, JobFailure("Unknown error", errorCode = "code", variables = mapOf("a" to 1)))
    verify(client).completeJob(1, mapOf("a" to 2))
  }

  @Test
  fun `an error for anything but a user task is refused, and nothing is sent for it`() {
    engine.pages = listOf(listOf(userTask(1, elementType = "SERVICE_TASK")))

    assertThat(endWithError().failure()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no user task")

    verify(client, never()).failJob(any(), any())
  }

  @Test
  fun `an error whose answer was lost leaves the task open, and the next look finds out`() {
    val tasks = delivered()
    whenever(client.failJob(any(), any())).doThrow(ZenBpmException.OutcomeUnknown("got no answer", "POST", "/v1/jobs/1/fail", null))

    assertThat(endWithError().failure()).isInstanceOf(ZenBpmException.OutcomeUnknown::class.java)
    verify(client, times(1)).failJob(any(), any())
    assertThat(tasks.ended).isEmpty()
    lookAt(1L to JobState.TERMINATED)

    assertThat(tasks.ended.single().reason).isEqualTo("delete")
  }

  @ParameterizedTest
  @CsvSource("COMPLETED, complete, The task is completed", "TERMINATED, delete, nothing says that this command did it", "FAILED, delete, nothing says that this command did it")
  fun `an error behind which a step failed is no proof of what ended the task`(state: JobState, reason: String, text: String) {
    val tasks = delivered()
    whenever(client.failJob(any(), any())).doThrow(refused(path = "/v1/jobs/1/fail"))
    engine.job = { userTask(it, state = state) }

    assertThat(endWithError().failure()).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContaining(text)

    assertThat(tasks.ended.single().reason).isEqualTo(reason)
  }

  // Without a delivery of the adapter

  @Test
  fun `without looks a task is completed all the same, a delivery of the application's own is told, and nothing is remembered`() {
    engine.pages = listOf((1L..100L).map { userTask(it) })
    val tasks = Tasks()
    val handle = application.subscribe(tasks) as TaskSubscriptionHandle
    application.repository.activateSubscriptionForTask("7", handle)

    (1L..100L).forEach { complete(it).within() }

    verify(client, times(100)).completeJob(any(), any())
    assertThat(tasks.ended.single().let { it.taskId to it.reason }).isEqualTo("7" to "complete")
    assertThat(application.repository.getDeliveredTaskIds(TaskType.USER)).isEmpty()
    assertThat(application.openTasks.isEmpty).isTrue()
  }

  @Test
  fun `a task that is completed after the delivery stopped ends silently, and nothing is remembered`() {
    val tasks = delivered()
    application.close()

    complete().within()

    assertThat(tasks.ended).isEmpty()
    assertThat(application.openTasks.isEmpty).isTrue()
  }

  @Test
  fun `nobody is told of an end after the delivery was closed, also when the handler of the task still ran`() {
    val tasks = delivered {
      complete().within()
      application.close()
    }

    assertThat(tasks.ended).isEmpty()
    assertThat(application.openTasks.isEmpty).isTrue()
  }

  @Test
  fun `a completion of a task nobody here wants is forgotten by the looks`() {
    delivered()
    engine.job = { userTask(it) }

    complete(5).within()
    lookAt(1L to JobState.COMPLETED)
    application.look()
    assertThat(application.openTasks.isEmpty).isFalse()
    application.look()

    assertThat(application.openTasks.isEmpty).isTrue()
  }

  private fun gone(status: Int) = ZenBpmException.Gone("was answered with $status", "POST", "/v1/jobs/1/complete", status)
}
