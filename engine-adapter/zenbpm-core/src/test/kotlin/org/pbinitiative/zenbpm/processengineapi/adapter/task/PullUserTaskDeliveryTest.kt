/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.DeletePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.refused
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.unavailable
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.userTask
import org.pbinitiative.zenbpm.processengineapi.adapter.within
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** What an engine does not do when a test wants it to, and what the delivery asks of it. */
@Timeout(60)
internal class PullUserTaskDeliveryTest {

  private val engine = ListedTasks()
  private val application = UserTaskApplication(engine.commands, "user-task-type").apply { stopClock() }

  @AfterEach
  fun close() {
    application.close()
    engine.close()
  }

  @Test
  fun `the handlers run one after another, on the thread that looks`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2), userTask(3)))
    val running = AtomicInteger()
    val seen = mutableListOf<Pair<Int, Thread>>()
    application.subscribe(Tasks {
      seen += running.incrementAndGet() to Thread.currentThread()
      Thread.sleep(50)
      running.decrementAndGet()
    })

    application.look()

    assertThat(seen).hasSize(3).containsOnly(1 to Thread.currentThread())
  }

  // What it asks for

  @Test
  fun `nothing is asked while nobody is subscribed to user tasks`() {
    application.look(3)

    assertThat(engine.requests).isEmpty()
  }

  @Test
  fun `what is kept of a task that got a command and no handler is no reason to look`() {
    engine.pages = listOf(listOf(userTask(1)))
    val subscriptions = ConcurrentSubscriptionRepository()
    val tasks = OpenUserTasks(subscriptions, keepsAll = true)
    val delivery = PullUserTaskDelivery(engine.commands.calls, subscriptions, tasks)

    tasks.during(1) { }
    delivery.refresh()

    assertThat(engine.requests).isEmpty()
    assertThat(tasks[1]).isNotNull()
  }

  @Test
  fun `a delivered task costs no request of its own, and neither does one of an element nobody wants`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2, element = "of another application")))
    application.subscribe(Tasks(), "task")

    application.look(3)

    assertThat(engine.requests).containsExactly("list 1", "instance 1001", "list 1", "list 1")
  }

  @Test
  fun `a restriction to the process is looked up once per instance, and only where all else fits`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2, element = "another"), userTask(3)))
    application.subscribe(Tasks(), "task", mapOf("processDefinitionKey" to "another-process", "activityInstanceId" to "10"))
    application.look()
    assertThat(engine.requests).containsExactly("list 1")
    application.subscribe(Tasks(), "task", mapOf("processDefinitionKey" to "another-process"))

    application.look(3)

    assertThat(engine.requests).containsExactly("list 1", "list 1", "instance 1001", "instance 1003", "list 1", "list 1")
  }

  @Test
  fun `a job of another element that shares the type is left alone`() {
    engine.pages = listOf(listOf(userTask(1, elementType = "SERVICE_TASK"), userTask(2).copy(listenerEventType = "end")))
    val tasks = Tasks().also { application.subscribe(it) }

    application.look()

    assertThat(tasks.all).isEmpty()
  }

  @Test
  fun `no delivery is made without a job type`() {
    listOf(emptyArray(), arrayOf("a", " ")).forEach {
      assertThatIllegalArgumentException().isThrownBy { UserTaskApplication(engine.commands, *it) }
    }
  }

  @Test
  fun `all pages are read before the first handler is called`() {
    engine.pages = listOf(listOf(userTask(1)), listOf(userTask(2)))
    val before = mutableListOf<List<String>>()
    application.subscribe(Tasks { before += engine.requests.filter { it.startsWith("list") } })

    application.look()

    assertThat(before).containsExactly(listOf("list 1", "list 2"), listOf("list 1", "list 2"))
  }

  // Lists the engine refuses because of their size

  @Test
  fun `a page the engine refuses is read in smaller ones, and every task in it is delivered`() {
    engine.pages = listOf((1L..100L).map { userTask(it) }, (101L..130L).map { userTask(it) })
    engine.refuses = { it.size > 60 }
    val tasks = Tasks().also { application.subscribe(it) }

    val log = logged { application.look() }

    assertThat(tasks.all.map { it.taskId }).containsExactlyElementsOf((1..130).map { "$it" })
    assertThat(engine.requests.filter { it.startsWith("list") }).containsExactly("list 1", "list 1 of 50", "list 2 of 50", "list 2")
    assertThat(log).doesNotContain("ZENBPM-140", "ZENBPM-151")
  }

  @Test
  fun `a task that is too large even alone keeps no other one away, neither its delivery nor its end, and is named once`() {
    engine.pages = listOf((1L..100L).map { userTask(it) }, listOf(userTask(101)))
    engine.refuses = { jobs -> jobs.any { it.key == 37L } }
    val tasks = Tasks().also { application.subscribe(it) }

    val log = logged { application.look(3) }
    assertThat(tasks.all.map { it.taskId }).containsExactlyElementsOf(((1..101) - 37).map { "$it" })
    assertThat("ZENBPM-151".toRegex().findAll(log).count()).isEqualTo(1)
    assertThat(log).contains("'user-task-type' 37").doesNotContain("ZENBPM-140")

    engine.job = { userTask(it, state = if (it == 5L) JobState.COMPLETED else JobState.ACTIVE) }
    engine.pages = listOf(engine.pages[0].map { if (it.key == 5L) userTask(200) else it }, engine.pages[1])
    application.look()
    assertThat(tasks.ended.map { it.taskId }).containsExactly("5")

    engine.refuses = { false }
    application.look()
    assertThat(tasks.all.last().taskId).isEqualTo("37")
    engine.refuses = { jobs -> jobs.any { it.key == 37L } }
    assertThat(logged { application.look() }).contains("ZENBPM-151")
  }

  @Test
  fun `a list that is read in parts is read no further than to its end`() {
    engine.pages = listOf((1L..12L).map { userTask(it) })
    engine.refuses = { jobs -> jobs.any { it.key == 12L } }
    val tasks = Tasks().also { application.subscribe(it) }

    application.look()

    assertThat(tasks.all.map { it.taskId }).containsExactlyElementsOf((1..11).map { "$it" })
    assertThat(engine.requests.filter { it.startsWith("list") }).containsExactly(
      "list 1", "list 1 of 50", "list 1 of 25", "list 1 of 5", "list 2 of 5", "list 3 of 5", "list 11 of 1", "list 12 of 1", "list 13 of 1",
    )
  }

  @Test
  fun `a list that is refused whatever its size is a failure, and not asked for job by job`() {
    engine.pages = listOf((1L..100L).map { userTask(it) })
    engine.refuses = { true }
    application.subscribe(Tasks())

    val log = logged { application.look() }

    assertThat(engine.requests).containsExactlyElementsOf(listOf("list 1", "list 1 of 50", "list 1 of 25", "list 1 of 5") + (1..5).map { "list $it of 1" } + "list 1000000000 of 1")
    assertThat(log).contains("ZENBPM-140").doesNotContain("ZENBPM-151")
  }

  @Test
  fun `five neighbours that are all too large keep no other task away, and no end`() {
    engine.pages = listOf((1L..12L).map { userTask(it) })
    val tasks = Tasks().also { application.subscribe(it) }
    application.look()
    assertThat(tasks.all).hasSize(12)
    engine.pages = listOf((1L..11L).map { userTask(it) } + userTask(13))
    engine.job = { key -> userTask(key, state = if (key == 12L) JobState.COMPLETED else JobState.ACTIVE) }
    engine.refuses = { jobs -> jobs.any { it.key <= 10 } }
    engine.requests.clear()

    val log = logged { application.look() }

    assertThat(tasks.all.map { it.taskId }.drop(12)).containsExactly("13")
    assertThat(tasks.ended.map { it.taskId }).containsExactly("12")
    assertThat(log).contains("ZENBPM-151", "'user-task-type' 10").doesNotContain("ZENBPM-140")
    // That it is the size is asked once in a look.
    assertThat(engine.requests.filter { it == "list 1000000000 of 1" }).hasSize(1)
  }

  @Test
  fun `a task whose variables cannot be read waits for a later look, and the others are delivered`() {
    val unreadable = object : AbstractMap<String, Any?>() {
      override val entries: Set<Map.Entry<String, Any?>> get() = throw IllegalArgumentException("The variables cannot be read.")
    }
    engine.pages = listOf(listOf(userTask(1), userTask(2, variables = unreadable), userTask(3)))
    val tasks = Tasks().also { application.subscribe(it) }

    val log = logged { application.look() }

    assertThat(tasks.all.map { it.taskId }).containsExactly("1", "3")
    assertThat(log).contains("ZENBPM-137", "The user task 2 ", "The variables cannot be read.")
  }

  // One look at a time

  @Test
  fun `a look a handler asks for is left out, and so is one on another thread`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2)))
    val tasks = Tasks {
      application.look()
      thread { application.look() }.join()
    }.also { application.subscribe(it) }

    application.look()

    assertThat(tasks.all.map { it.taskId }).containsExactly("1", "2")
    assertThat(engine.requests.filter { it == "list 1" }).hasSize(1)
  }

  // Failures of the engine

  @Test
  fun `the tasks of the pages before one that fails are delivered, and each outage is said once`() {
    engine.pages = listOf(listOf(userTask(1)), listOf(userTask(2)))
    val outage: (JobFilter, Int) -> List<JobRef> = { _, page -> if (page == 2) throw unavailable() else engine.pages[page - 1] }
    val tasks = Tasks().also { application.subscribe(it) }

    engine.list = outage
    val first = logged { application.look(3) }
    assertThat(tasks.all.map { it.taskId }).containsExactly("1")
    engine.list = { _, page -> engine.pages[page - 1] }
    application.look()
    assertThat(tasks.all.map { it.taskId }).containsExactly("1", "2")
    engine.list = outage
    val second = logged { application.look(3) }

    assertThat(listOf(first, second).map { "ZENBPM-140".toRegex().findAll(it).count() }).containsExactly(1, 1)
  }

  @Test
  fun `a list the engine refuses keeps no other job type away, and one it does not answer ends the look`() {
    UserTaskApplication(engine.commands, "refused", "user-task-type").use { application ->
      engine.pages = listOf(listOf(userTask(1)))
      var failure: RuntimeException = refused(path = "/v1/jobs")
      engine.list = { filter, _ -> if (filter.type == "refused") throw failure else engine.pages.single() }
      val tasks = Tasks().also { application.subscribe(it) }

      failure = unavailable()
      application.look()
      assertThat(tasks.all).isEmpty()
      failure = refused(path = "/v1/jobs")
      application.look()

      assertThat(tasks.all).hasSize(1)
    }
  }

  @Test
  fun `a task whose instance is not there yet or has ended is offered at each look, and is new then`() {
    engine.pages = listOf(listOf(userTask(1)))
    val rows = listOf(null, DeliveryUnderTest.instanceRef(1001).copy(state = ProcessInstanceState.COMPLETED), DeliveryUnderTest.instanceRef(1001).copy(state = ProcessInstanceState.TERMINATED))
    val tasks = Tasks().also { application.subscribe(it) }

    rows.forEach { row -> engine.instance = { row }; application.look() }
    assertThat(tasks.all).isEmpty()
    // An incident elsewhere: its tasks are open.
    engine.instance = { DeliveryUnderTest.instanceRef(it).copy(state = ProcessInstanceState.FAILED) }
    application.look()

    assertThat(tasks.reasons).containsExactly("create")
  }

  @Test
  fun `an instance that cannot be read keeps no other task away, and is read again after growing pauses`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2)))
    engine.instance = { if (it == 1001L) throw refused() else DeliveryUnderTest.instanceRef(it) }
    val tasks = Tasks().also { application.subscribe(it) }

    application.look(8)

    assertThat(tasks.all.map { it.taskId }).containsExactly("2")
    // At the looks 1, 2, 4 and 8.
    assertThat(engine.requests.filter { it == "instance 1001" }).hasSize(4)
  }

  @Test
  fun `a read without an answer ends the look, and the one after the next passes its task over`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2), userTask(3)))
    engine.instance = { if (it == 1001L) throw unavailable() else DeliveryUnderTest.instanceRef(it) }
    val tasks = Tasks().also { application.subscribe(it) }

    application.look()
    assertThat(tasks.all).isEmpty()
    application.look(3)

    assertThat(tasks.all.map { it.taskId }).containsExactly("2", "3")
    // It ended the looks 1, 2 and 4, and look 3 went on without it.
    assertThat(engine.requests.filter { it == "instance 1001" }).hasSize(3)
  }

  // Failures of a handler

  @Test
  fun `a handler that always fails gets its task after pauses that double up to sixty-four looks`() {
    engine.pages = listOf(listOf(userTask(1)))
    var look = 0
    val offered = mutableListOf<Int>()
    application.subscribe(Tasks { offered += look; throw IllegalStateException("never") })

    repeat(260) { look++; application.look() }

    assertThat(offered).containsExactly(1, 2, 4, 8, 16, 32, 64, 128, 192, 256)
  }

  @Test
  fun `the pause of a handler that failed is not one of the handler that takes its place`() {
    engine.pages = listOf(listOf(userTask(1)))
    val before = application.subscribe(Tasks { throw IllegalStateException("never") })
    application.look(5)
    application.unsubscribe(before)
    val tasks = Tasks().also { application.subscribe(it) }

    application.look()
    engine.pages = listOf(listOf(userTask(1, "kermit")))
    application.look()

    assertThat(tasks.reasons).containsExactly("create", "assign")
  }

  @Test
  fun `a task whose first delivery failed is still a new one when somebody was assigned meanwhile`() {
    val tasks = failingAtFirst()

    engine.pages = listOf(listOf(userTask(1)))
    application.look()
    engine.pages = listOf(listOf(userTask(1, "kermit")))
    application.look(2)

    assertThat(tasks.all.map { it.information.reason to it.assignee }).containsExactly("create" to null, "create" to "kermit")
  }

  @Test
  fun `an assignment whose delivery failed is told although it was taken back meanwhile`() {
    engine.pages = listOf(listOf(userTask(1)))
    var broken = false
    val tasks = Tasks { check(!broken) }.also { application.subscribe(it) }
    application.look()

    broken = true
    engine.pages = listOf(listOf(userTask(1, "kermit")))
    application.look()
    broken = false
    engine.pages = listOf(listOf(userTask(1)))
    application.look(2)

    assertThat(tasks.all.map { it.information.reason to it.assignee }).containsExactly("create" to null, "assign" to "kermit", "assign" to null)
  }

  // The end of a subscription, and of the delivery

  @Test
  fun `a subscription that ends while the payload is read gets nothing`() {
    engine.pages = listOf(listOf(userTask(1)))
    val tasks = Tasks()
    val subscription = application.subscribe(tasks)
    engine.instance = { application.unsubscribe(subscription); DeliveryUnderTest.instanceRef(it) }

    application.look()

    assertThat(tasks.all).isEmpty()
  }

  @Test
  fun `an ended subscription hears of no change, and the task stays its own while nobody else wants it`() {
    engine.pages = listOf(listOf(userTask(1)))
    val tasks = Tasks()
    val subscription = application.subscribe(tasks)
    application.look()

    application.unsubscribe(subscription)
    engine.pages = listOf(listOf(userTask(1, "kermit")))
    application.look(2)

    assertThat(tasks.reasons).containsExactly("create")
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isSameAs(subscription)
  }

  @Test
  fun `no handler is called after the delivery was closed, and the next delivery gets every task as a new one`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2)))
    val running = CountDownLatch(1)
    val closed = CountDownLatch(1)
    val tasks = Tasks { running.countDown(); closed.await() }.also { application.subscribe(it) }
    val look = thread { application.look() }

    running.await()
    application.close()
    closed.countDown()
    look.join()
    application.look()

    assertThat(tasks.all.map { it.taskId }).containsExactly("1")
    assertThat(engine.requests).containsExactly("list 1", "instance 1001")
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isNull()
    assertThat(application.openTasks.isEmpty).isTrue()
    PullUserTaskDelivery(engine.commands.calls, application.repository, application.openTasks).refresh()
    assertThat(tasks.all.map { it.taskId to it.information.reason }).containsExactly("1" to "create", "1" to "create", "2" to "create")
  }

  @Test
  fun `nothing is left of a task that a look finds while the delivery is closed`() {
    engine.pages = listOf(listOf(userTask(1)))
    // At the first read, which is that of the restriction. The task is known only after it.
    engine.instance = { if ("instance 1001" !in engine.requests.dropLast(1)) application.close(); DeliveryUnderTest.instanceRef(it) }
    val tasks = Tasks().also { application.subscribe(it, restrictions = mapOf("processInstanceId" to "1001")) }

    application.look()

    assertThat(tasks.all).isEmpty()
    assertThat(application.openTasks.isEmpty).isTrue()
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isNull()
  }

  @Test
  fun `a look at a delivery that is closed leaves the tasks to the next delivery`() {
    engine.pages = listOf(listOf(userTask(1)))
    val tasks = Tasks().also { application.subscribe(it) }
    application.close()
    val next = PullUserTaskDelivery(engine.commands.calls, application.repository, application.openTasks)
    next.refresh()

    application.look()
    next.refresh()

    assertThat(tasks.reasons).containsExactly("create")
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isNotNull
  }

  @Test
  fun `a delivery that is closed reads no further page, and what a handler throws then is no failure of the task`() {
    engine.pages = listOf(listOf(userTask(1)), listOf(userTask(2)))
    engine.list = { _, page -> if (page == 1) engine.pages[0].also { application.close() } else engine.pages[1] }
    application.subscribe(Tasks())
    application.look()
    assertThat(engine.requests).containsExactly("list 1")

    engine.list = { _, page -> engine.pages[page - 1] }
    val next = UserTaskApplication(engine.commands, "user-task-type")
    next.subscribe(Tasks { next.close(); error("interrupted") })
    assertThat(logged { next.look() }).contains("ZENBPM-142").doesNotContain("ZENBPM-139")
  }

  // The end of a task

  private fun delivered(vararg keys: Long, tasks: Tasks = Tasks()): Tasks {
    engine.pages = listOf(keys.map { userTask(it) })
    application.subscribe(tasks)
    application.look()
    assertThat(tasks.all).hasSize(keys.size)
    return tasks
  }

  @ParameterizedTest
  @CsvSource("ACTIVE, ", "UNKNOWN, ", "COMPLETED, complete", "TERMINATED, delete", "FAILED, delete")
  fun `what the job of a task says that is not listed decides`(state: JobState, reason: String?) {
    val tasks = delivered(1)
    engine.pages = listOf(emptyList())
    engine.job = { userTask(it, state = state) }

    application.look(3)

    assertThat(tasks.ended.map { it.reason }).isEqualTo(listOfNotNull(reason))
    assertThat(application.openTasks.isEmpty).isEqualTo(reason != null)
  }

  @Test
  fun `only two answers in a row that there is no such job end a task`() {
    val tasks = delivered(1)
    engine.pages = listOf(emptyList())

    listOf(null, userTask(1), null).forEach { answer -> engine.job = { answer }; application.look() }
    assertThat(tasks.ended).isEmpty()
    application.look()

    assertThat(tasks.ended.single().reason).isEqualTo("delete")
  }

  @Test
  fun `a page that fails, of whatever job type, ends no task`() {
    UserTaskApplication(engine.commands, "another", "user-task-type").use { application ->
      engine.list = { filter, _ -> if (filter.type == "another") emptyList() else engine.pages.single() }
      engine.pages = listOf(listOf(userTask(1)))
      val tasks = Tasks().also { application.subscribe(it) }
      application.look()

      engine.pages = listOf(emptyList())
      engine.job = { userTask(it, state = JobState.COMPLETED) }
      engine.list = { filter, _ -> if (filter.type == "another") throw refused(path = "/v1/jobs") else emptyList() }
      application.look(3)
      assertThat(tasks.ended).isEmpty()
      assertThat(engine.requests).doesNotContain("job 1")

      engine.list = { _, _ -> emptyList() }
      application.look()
      assertThat(tasks.ended).hasSize(1)
    }
  }

  @Test
  fun `a job that cannot be read keeps the end of no other task away, also not one that is never answered`() {
    listOf(refused(path = "/v1/jobs/1"), unavailable()).forEach { failure ->
      UserTaskApplication(engine.commands, "user-task-type").use { application ->
        engine.pages = listOf(listOf(userTask(1), userTask(2), userTask(3)))
        val tasks = Tasks().also { application.subscribe(it) }
        application.look()

        engine.pages = listOf(emptyList())
        engine.job = { if (it == 1L) throw failure else userTask(it, state = JobState.TERMINATED) }
        assertThat("ZENBPM-140".toRegex().findAll(logged { application.look(4) }).count()).isEqualTo(1)

        assertThat(tasks.ended.map { it.taskId }).containsExactlyInAnyOrder("2", "3")
        assertThat(application.repository.getActiveSubscriptionForTask("1")).isNotNull
      }
    }
  }

  @Test
  fun `a termination handler that throws keeps no other end away`() {
    engine.pages = listOf(listOf(userTask(1), userTask(2)))
    val ended = mutableListOf<String>()
    application.subscriptions.subscribeForTask(SubscribeForTaskCmd(emptyMap(), TaskType.USER, null, null, Tasks()) { ended += it.taskId; throw AssertionError("no") }).get()
    application.look()
    engine.pages = listOf(emptyList())
    engine.job = { userTask(it, state = JobState.COMPLETED) }

    val log = logged { application.look(3) }

    assertThat(ended).containsExactlyInAnyOrder("1", "2")
    assertThat(log).contains("ZENBPM-144")
  }

  @Test
  fun `a task that ended is suppressed until two complete looks in a row do not list it`() {
    val tasks = delivered(1)
    val listed = engine.pages
    fun lookAt(pages: List<List<JobRef>>) { engine.pages = pages; application.look() }
    engine.job = { userTask(it, state = JobState.COMPLETED) }
    val nothing = listOf(emptyList<JobRef>())
    application.ahead = Duration.ofMinutes(1)

    lookAt(nothing)
    assertThat(tasks.ended).hasSize(1)
    lookAt(nothing)
    lookAt(listed)
    lookAt(nothing)
    engine.list = { _, _ -> throw refused(path = "/v1/jobs") }
    application.look()
    assertThat(application.openTasks.isEmpty).isFalse()
    engine.list = { _, page -> engine.pages[page - 1] }
    lookAt(nothing)

    assertThat(application.openTasks.isEmpty).isTrue()
    assertThat(tasks.all).hasSize(1)
    // The one read that told how it ended was enough.
    assertThat(engine.requests.filter { it == "job 1" }).hasSize(1)
  }

  @Test
  fun `a task that failed and is listed again is read a while later, and is a new one when it is active`() {
    val tasks = delivered(1)
    val listed = engine.pages
    engine.pages = listOf(emptyList())
    engine.job = { userTask(it, state = JobState.FAILED) }
    application.look()
    engine.pages = listed

    application.look()
    assertThat(engine.requests.filter { it == "job 1" }).hasSize(1)
    application.ahead = Duration.ofSeconds(2)
    application.look()
    assertThat(tasks.all).hasSize(1)
    engine.job = { userTask(it, "kermit") }
    application.look()

    assertThat(tasks.reasons).containsExactly("create", "create")
    // As the job says it, and not the list.
    assertThat(tasks.all.last().assignee).isEqualTo("kermit")
    assertThat(application.repository.getActiveSubscriptionForTask("1")).isNotNull
    engine.pages = listOf(emptyList())
    engine.job = { userTask(it, state = JobState.TERMINATED) }
    application.look()
    assertThat(tasks.ended.map { it.reason }).containsExactly("delete", "delete")
  }

  @Test
  fun `a task that failed and turns out to be over is not asked for again`() {
    val tasks = delivered(1)
    val listed = engine.pages
    engine.pages = listOf(emptyList())
    engine.job = { userTask(it, state = JobState.FAILED) }
    application.look()
    engine.pages = listed
    engine.job = { userTask(it, state = JobState.TERMINATED) }
    application.ahead = Duration.ofMinutes(1)

    application.look(3)

    assertThat(engine.requests.filter { it == "job 1" }).hasSize(2)
    assertThat(tasks.all).hasSize(1)
    assertThat(tasks.ended).hasSize(1)
  }

  @Test
  fun `a task that comes again shows its new inputs, also those the application had deleted before`() {
    val tasks = delivered(1)
    engine.pages = listOf(listOf(userTask(1, variables = mapOf("mapped" to 1))))
    application.modification.update(DeletePayloadTaskCmd("1", listOf("mapped"))).within()
    val listed = engine.pages
    engine.pages = listOf(emptyList())
    engine.job = { userTask(it, state = JobState.FAILED) }
    application.look()
    engine.job = { userTask(it, variables = mapOf("mapped" to 2)) }
    engine.pages = listed
    application.ahead = Duration.ofSeconds(2)
    engine.requests.clear()

    application.look(3)

    assertThat(tasks.reasons).containsExactly("create", "create")
    assertThat(tasks.all.last().payload).isEqualTo(mapOf("mapped" to 2))
    // The change before the end is none of the task that came again, so nothing is read for it.
    assertThat(engine.requests.filter { it == "instance 1001" }).hasSize(1)
  }

  @Test
  fun `a task that is completed while the look reads whether it came again is not delivered`() {
    val tasks = delivered(1)
    val listed = engine.pages
    engine.pages = listOf(emptyList())
    engine.job = { userTask(it, state = JobState.FAILED) }
    application.look()
    engine.pages = listed
    application.ahead = Duration.ofSeconds(2)
    engine.job = { key -> application.completion.completeTask(CompleteTaskCmd("$key")).within(); userTask(key) }

    application.look(3)

    assertThat(tasks.all).hasSize(1)
    assertThat(tasks.ended).hasSize(1)
  }

  /** Subscribes a handler that keeps its first task and then throws. */
  private fun failingAtFirst(): Tasks {
    var failed = false
    return Tasks { if (!failed) { failed = true; error("not yet") } }.also { application.subscribe(it) }
  }
}
