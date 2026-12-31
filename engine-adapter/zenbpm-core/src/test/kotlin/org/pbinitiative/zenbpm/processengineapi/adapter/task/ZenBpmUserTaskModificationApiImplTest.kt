/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AddCandidateGroupTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AddCandidateUserTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AssignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.ClearCandidateGroupsTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.ClearCandidateUsersTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.RemoveCandidateGroupTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.RemoveCandidateUserTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.SetCandidateGroupsTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.SetCandidateUsersTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.UnassignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeDatesModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeDatesModifyTaskCmd.ClearDueDateTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeDatesModifyTaskCmd.ClearFollowUpDateTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeDatesModifyTaskCmd.SetDueDateTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeDatesModifyTaskCmd.SetFollowUpDateTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.ClearPayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.DeletePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.UpdatePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.CompositeModifyTaskCmd
import dev.bpmcrafters.processengineapi.task.ModifyTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.failure
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.refused
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.unavailable
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.userTask
import org.pbinitiative.zenbpm.processengineapi.adapter.within
import java.time.Duration
import java.time.OffsetDateTime
import java.util.concurrent.CompletableFuture

@Timeout(60)
internal class ZenBpmUserTaskModificationApiImplTest {

  private val engine = ListedTasks()
  private val application = UserTaskApplication(engine.commands, "user-task-type").apply { stopClock() }
  private val client = engine.client

  @AfterEach
  fun close() {
    application.close()
    engine.close()
  }

  private fun update(cmd: ModifyTaskCmd): CompletableFuture<Empty> = application.modification.update(cmd)

  private fun delivered(then: (HandledTask) -> Unit = {}): Tasks {
    engine.pages = listOf(listOf(userTask(1)))
    val tasks = Tasks(then).also { application.subscribe(it) }
    application.look()
    assertThat(tasks.all).hasSize(1)
    return tasks
  }

  // Assignment

  @Test
  fun `an assignment is one call after a look at the job, and so is its end`() {
    delivered()
    engine.requests.clear()

    update(AssignTaskCmd("1", "kermit")).within()
    update(UnassignTaskCmd("1")).within()

    verify(client).assignJob(1, "kermit")
    verify(client).assignJob(1, null)
    assertThat(engine.requests).containsExactly("job 1", "job 1")
  }

  /** The list may have been made before the assignment. */
  @Test
  fun `an assignment is told once, also when the first list after it is an old one`() {
    val tasks = delivered()
    val old = engine.pages
    whenever(client.assignJob(any(), anyOrNull())).doAnswer { engine.pages = listOf(listOf(userTask(1, it.getArgument(1)))) }

    update(AssignTaskCmd("1", "kermit")).within()
    val current = engine.pages
    listOf(old, current, current).forEach { engine.pages = it; application.look() }

    assertThat(tasks.all.map { it.information.reason to it.assignee }).containsExactly("create" to null, "assign" to "kermit")
  }

  @ParameterizedTest
  @ValueSource(strings = ["", " "])
  fun `an assignee without a name is refused by the call`(name: String) {
    delivered()

    assertThatIllegalArgumentException().isThrownBy { update(AssignTaskCmd("1", name)) }.withMessageContaining("UnassignTaskCmd")

    verify(client, never()).assignJob(any(), anyOrNull())
  }

  @Test
  fun `the job of anything but a user task is refused, and nothing is sent for it`() {
    engine.pages = listOf(listOf(userTask(1, elementType = "SERVICE_TASK"), userTask(2).copy(listenerEventType = "end")))

    listOf("1", "2").forEach {
      assertThat(update(AssignTaskCmd(it, "kermit")).failure()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContainingAll("'$it'", "no user task")
    }
    assertThatIllegalArgumentException().isThrownBy { update(AssignTaskCmd("a", "kermit")) }

    verify(client, never()).assignJob(any(), anyOrNull())
  }

  /** The engine would assign it all the same. */
  @ParameterizedTest
  @CsvSource("COMPLETED, complete", "TERMINATED, delete", "FAILED, delete")
  fun `a task that has ended is refused, and ends here`(state: JobState, reason: String) {
    val tasks = delivered()
    engine.job = { userTask(it, state = state) }

    assertThat(update(AssignTaskCmd("1", "kermit")).failure()).isInstanceOf(ZenBpmException.Gone::class.java).hasMessageContaining(state.wireName)

    assertThat(tasks.ended.single().reason).isEqualTo(reason)
    verify(client, never()).assignJob(any(), anyOrNull())
  }

  @Test
  fun `a task the engine does not know is refused, and one of ours is not taken for ended because of that`() {
    val tasks = delivered()
    engine.job = { null }

    listOf("1", "2").forEach { id ->
      assertThat(update(AssignTaskCmd(id, "kermit")).failure()).isInstanceOfSatisfying(ZenBpmException.Gone::class.java) { assertThat(it.status).isEqualTo(404) }
    }

    assertThat(tasks.ended).isEmpty()
  }

  // Payload

  /** The variables of the row the task is in, as a test wants them. */
  private var row: Map<String, Any?> = emptyMap()

  private var rowType = ProcessType.DEFAULT

  /** A delivered task whose job has a copy of these [variables], which the row has as well. */
  private fun deliveredWith(variables: Map<String, Any?>, type: ProcessType = ProcessType.DEFAULT, then: (HandledTask) -> Unit = {}): Tasks {
    row = variables
    rowType = type
    engine.pages = listOf(listOf(userTask(1, variables = variables)))
    engine.instance = { DeliveryUnderTest.instanceRef(it, rowType).copy(variables = row) }
    whenever(client.setVariables(any(), any())).doAnswer { row = row + it.getArgument<Map<String, Any?>>(1) }
    whenever(client.deleteVariable(any(), any())).doAnswer { call -> (call.getArgument<String>(1) in row).also { row = row - call.getArgument<String>(1) } }
    val tasks = Tasks(then).also { application.subscribe(it) }
    application.look()
    assertThat(tasks.all).hasSize(1)
    return tasks
  }

  private fun set(vararg variables: Pair<String, Any?>) = update(UpdatePayloadTaskCmd("1", mapOf(*variables)))

  private fun delete(vararg names: String) = update(DeletePayloadTaskCmd("1", listOf(*names)))

  @Test
  fun `a change of the payload goes to the row of the task, and the next look tells it once`() {
    val tasks = deliveredWith(mapOf("a" to 1, "b" to 1))

    set("a" to 2, "c" to null).within()
    application.look(2)
    delete("b").within()
    application.look(2)

    verify(client).setVariables(1001, mapOf("a" to 2, "c" to null))
    verify(client).deleteVariable(1001, "b")
    assertThat(tasks.all.map { it.information.reason to it.payload }).containsExactly(
      "create" to mapOf("a" to 1, "b" to 1), "update" to mapOf("a" to 2, "b" to 1, "c" to null), "update" to mapOf("a" to 2, "c" to null),
    )
  }

  @Test
  fun `a deleted variable is hidden in the job only, and is there again when anybody sets it`() {
    val tasks = deliveredWith(mapOf("a" to 1))

    delete("a").within()
    application.look()
    row = mapOf("a" to 5)
    application.ahead = Duration.ofSeconds(2)
    application.look()

    assertThat(tasks.all.map { it.payload }).containsExactly(mapOf("a" to 1), emptyMap(), mapOf("a" to 5))
  }

  @Test
  fun `each name is deleted by one call, also behind one that does not exist`() {
    deliveredWith(mapOf("a" to 1, "c" to 1))

    delete("a", "b", "c", "a").within()

    assertThat(row).isEmpty()
    verify(client, times(3)).deleteVariable(any(), any())
  }

  @Test
  fun `nothing is asked and nothing is sent for a change without content`() {
    deliveredWith(emptyMap())
    engine.requests.clear()

    set().within()
    delete().within()

    assertThat(engine.requests).isEmpty()
    verify(client, never()).setVariables(any(), any())
  }

  @Test
  fun `what a command supplies is asked for once, not on the thread of the caller, and before anything is sent`() {
    deliveredWith(emptyMap())
    engine.requests.clear()
    val threads = mutableListOf<Thread>()

    update(UpdatePayloadTaskCmd("1", PayloadSupplier { threads += Thread.currentThread(); assertThat(engine.requests).isEmpty(); mapOf("a" to 1) })).within()

    assertThat(threads.single()).isNotSameAs(Thread.currentThread())
  }

  @Test
  fun `a change that is made while the handler runs is told by the next look`() {
    var first = true
    val tasks = deliveredWith(mapOf("a" to 1)) { if (first) { first = false; set("a" to 2).within() } }

    application.look(2)

    assertThat(tasks.all.map { it.information.reason to it.payload["a"] }).containsExactly("create" to 1, "update" to 2)
  }

  @Test
  fun `an assignment and a change of the payload are told together`() {
    val tasks = deliveredWith(mapOf("a" to 1))

    set("a" to 2).within()
    engine.pages = listOf(listOf(userTask(1, "kermit")))
    application.look(2)

    assertThat(tasks.all.map { Triple(it.information.reason, it.assignee, it.payload["a"]) }).containsExactly(Triple("create", null, 1), Triple("assign", "kermit", 2))
  }

  @Test
  fun `a delivery of a change that failed is still owed`() {
    var broken = false
    val tasks = deliveredWith(mapOf("a" to 1)) { check(!broken) }

    set("a" to 2).within()
    broken = true
    application.look()
    broken = false
    application.look(2)

    assertThat(tasks.reasons).containsExactly("create", "update", "update")
  }

  // A node that lags behind

  @Test
  fun `a change that the next look does not see yet is told when it can be seen, and otherwise nothing is told twice`() {
    val tasks = deliveredWith(mapOf("a" to 1))
    val old = row

    set("a" to 2).within()
    val current = row
    row = old
    application.look()
    row = current
    application.look()
    // Within two seconds nothing is read for it.
    assertThat(tasks.all.map { it.payload["a"] }).containsExactly(1, 1)
    application.ahead = Duration.ofSeconds(2)
    application.look()
    engine.requests.clear()
    application.look(3)

    assertThat(tasks.all.map { it.information.reason to it.payload["a"] }).containsExactly("create" to 1, "update" to 1, "update" to 2)
    assertThat(engine.requests).containsOnly("list 1")
  }

  @Test
  fun `a change that the next look has seen is read once more and not told again`() {
    val tasks = deliveredWith(mapOf("a" to 1, "b" to listOf(1.5, mapOf("c" to null))))

    set("a" to 2).within()
    application.look()
    application.ahead = Duration.ofSeconds(2)
    engine.requests.clear()
    application.look(3)

    assertThat(tasks.reasons).containsExactly("create", "update")
    assertThat(engine.requests.filter { it == "instance 1001" }).hasSize(1)
  }

  /** Hash codes of 32 bits are the same for these. */
  @Test
  fun `a late correction is told however alike the two payloads are`() {
    listOf(
      mapOf("a" to true, "e" to false) to mapOf("a" to false, "e" to true),
      mapOf("a" to "Aa") to mapOf("a" to "BB"),
      mapOf("a" to listOf(mapOf("x" to "Aa"))) to mapOf("a" to listOf(mapOf("x" to "BB"))),
    ).forEach { (old, current) ->
      assertThat(old.hashCode()).isEqualTo(current.hashCode())
      UserTaskApplication(engine.commands, "user-task-type").use { application ->
        application.stopClock()
        engine.pages = listOf(listOf(userTask(1)))
        engine.instance = { DeliveryUnderTest.instanceRef(it).copy(variables = old) }
        val tasks = Tasks().also { application.subscribe(it) }
        application.look()

        application.modification.update(UpdatePayloadTaskCmd("1", current)).within()
        application.look()
        engine.instance = { DeliveryUnderTest.instanceRef(it).copy(variables = current) }
        application.ahead = Duration.ofSeconds(2)
        application.look(2)

        assertThat(tasks.all.map { it.payload }).containsExactly(old, old, current)
      }
    }
  }

  @Test
  fun `a change that is told later than that needs no second look`() {
    val tasks = deliveredWith(mapOf("a" to 1))

    set("a" to 2).within()
    application.ahead = Duration.ofSeconds(2)
    engine.requests.clear()
    application.look(3)

    assertThat(tasks.reasons).containsExactly("create", "update")
    assertThat(engine.requests.filter { it == "instance 1001" }).hasSize(1)
  }

  @Test
  fun `a late correction that the handler refuses is still owed`() {
    var broken = false
    val tasks = deliveredWith(mapOf("a" to 1)) { check(!broken) }
    val old = row
    set("a" to 2).within()
    val current = row
    row = old
    application.look()
    row = current
    application.ahead = Duration.ofSeconds(2)

    broken = true
    application.look()
    broken = false
    application.look(2)

    assertThat(tasks.all.map { it.payload["a"] }).containsExactly(1, 1, 2, 2)
  }

  @ParameterizedTest
  @ValueSource(booleans = [true, false])
  fun `a change whose answer never came is told if it was made`(made: Boolean) {
    val tasks = deliveredWith(mapOf("a" to 1))
    whenever(client.setVariables(any(), any())).doAnswer { if (made) row = mapOf("a" to 2); throw unavailable() }

    assertThat(set("a" to 2).failure()).isInstanceOf(ZenBpmException.Unavailable::class.java)
    application.ahead = Duration.ofSeconds(2)
    application.look(2)

    assertThat(tasks.reasons).isEqualTo(listOf("create") + if (made) listOf("update") else emptyList())
  }

  @Test
  fun `a change the engine refused is not told`() {
    val tasks = deliveredWith(mapOf("a" to 1))
    whenever(client.setVariables(any(), any())).doThrow(refused(400))

    assertThat(set("a" to 2).failure()).isInstanceOf(ZenBpmException.Permanent::class.java)
    application.ahead = Duration.ofSeconds(2)
    engine.requests.clear()
    application.look()

    assertThat(tasks.reasons).containsExactly("create")
    assertThat(engine.requests).containsExactly("list 1")
  }

  @Test
  fun `a row or a variable that a node does not know yet is asked for again, and any other missing variable is not`() {
    deliveredWith(mapOf("a" to 1))
    var unknown = 3
    whenever(client.setVariables(any(), any())).doAnswer { if (unknown-- > 0) throw refused(404) }
    set("a" to 2).within()
    verify(client, times(4)).setVariables(any(), any())
    // Another change in between takes nothing away from that.
    set("c" to 1).within()

    unknown = 3
    whenever(client.deleteVariable(any(), any())).doAnswer { unknown-- <= 0 }
    delete("b").within()
    verify(client).deleteVariable(1001, "b")
    unknown = 3
    delete("a").within()
    verify(client, times(4)).deleteVariable(1001, "a")
  }

  @Test
  fun `a row the engine really does not have fails the change`() {
    deliveredWith(mapOf("a" to 1))
    whenever(client.setVariables(any(), any())).doThrow(refused(404))

    assertThat(set("a" to 2).failure()).isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(404) }
  }

  /** Somebody else may have deleted it. But nothing proves that, and the application would take a value for deleted that is still there. */
  @Test
  fun `a deletion of what was set a moment ago is not said to be done when no node knows the variable`() {
    deliveredWith(mapOf("a" to 1))
    set("a" to 2).within()
    whenever(client.deleteVariable(any(), any())).doReturn(false)

    assertThat(delete("a").failure()).isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(404) }.hasMessageContaining("'a'")

    // Later than that it is an answer.
    application.ahead = Duration.ofSeconds(2)
    delete("a").within()
  }

  @Test
  fun `a variable that was set and deleted a moment ago may be deleted again`() {
    deliveredWith(mapOf("a" to 1))
    set("a" to 2).within()

    delete("a").within()
    delete("a").within()

    verify(client, times(2)).deleteVariable(1001, "a")
  }

  // A multi-instance element

  @Test
  fun `nothing is changed while nobody knows whether a variable belongs to one iteration`() {
    deliveredWith(mapOf("item" to 1), ProcessType.MULTI_INSTANCE)
    engine.instance = { null }

    listOf(composite(AssignTaskCmd("1", "kermit"), UpdatePayloadTaskCmd("1", mapOf("item" to 2))), DeletePayloadTaskCmd("1", listOf("item"))).forEach {
      assertThat(update(it).failure()).isInstanceOf(ZenBpmException.Permanent::class.java).hasMessageContainingAll("'item'", "Nothing was changed")
    }

    verify(client, never()).assignJob(any(), anyOrNull())
    verify(client, never()).setVariables(any(), any())
    verify(client, never()).deleteVariable(any(), any())
  }

  @Test
  fun `what belongs to one iteration is not changed, and what all of them share is`() {
    deliveredWith(mapOf("item" to 1, "mapped" to 1), ProcessType.MULTI_INSTANCE)

    listOf(set("shared" to 1, "item" to 2), delete("mapped")).zip(listOf("'item'", "'mapped'")).forEach { (future, name) ->
      assertThat(future.failure()).isInstanceOf(UnsupportedOperationException::class.java).hasMessageContaining(name).hasMessageNotContaining("shared")
    }
    verify(client, never()).setVariables(any(), any())
    verify(client, never()).deleteVariable(any(), any())

    set("shared" to 1).within()
    delete("shared").within()
    verify(client).setVariables(1001, mapOf("shared" to 1))
    verify(client).deleteVariable(1001, "shared")
  }

  // What is not supported, and several changes at once

  /** A command of the application's own, for which the API leaves room. */
  private class ChangeTheWeather(override val taskId: String) : ModifyTaskCmd

  private class ChangeTheOffice(taskId: String) : ChangeAssignmentModifyTaskCmd(taskId)

  private fun composite(vararg commands: ModifyTaskCmd) = CompositeModifyTaskCmd("1", listOf(*commands))

  @TestFactory
  fun `what ZenBPM does not have is refused by the call, alone and within a composite`(): List<DynamicTest> {
    val now = OffsetDateTime.now()
    return listOf(
      AddCandidateGroupTaskCmd("1", "a"), RemoveCandidateGroupTaskCmd("1", "a"), SetCandidateGroupsTaskCmd("1", listOf("a")), ClearCandidateGroupsTaskCmd("1"),
      AddCandidateUserTaskCmd("1", "a"), RemoveCandidateUserTaskCmd("1", "a"), SetCandidateUsersTaskCmd("1", listOf("a")), ClearCandidateUsersTaskCmd("1"),
      ChangeTheOffice("1"), SetDueDateTaskCmd("1", now), ClearDueDateTaskCmd("1"), SetFollowUpDateTaskCmd("1", now), ClearFollowUpDateTaskCmd("1"), ClearPayloadTaskCmd("1"),
      ChangeTheWeather("1"),
    ).map { command ->
      val reason = when (command) {
        is ChangeAssignmentModifyTaskCmd -> "neither candidate users nor candidate groups"
        is ChangeDatesModifyTaskCmd -> "no due date and no follow-up date"
        is ClearPayloadTaskCmd -> "by their names"
        else -> "nothing else"
      }
      DynamicTest.dynamicTest("${command::class.simpleName}") {
        listOf(command, composite(AssignTaskCmd("1", "kermit"), command), composite(AssignTaskCmd("1", "kermit"), composite(composite(command)))).forEach {
          assertThatThrownBy { update(it) }.isInstanceOf(UnsupportedOperationException::class.java).hasMessageContainingAll("${command::class.simpleName} ", reason)
        }
        assertThat(engine.requests).isEmpty()
        verify(client, never()).assignJob(any(), anyOrNull())
      }
    }
  }

  @Test
  fun `a composite is carried out in its order after one look at the job, and told once`() {
    val tasks = deliveredWith(mapOf("a" to 1, "b" to 1))
    engine.requests.clear()

    update(composite(UpdatePayloadTaskCmd("1", mapOf("a" to 2)), composite(DeletePayloadTaskCmd("1", listOf("b", "a"))), UnassignTaskCmd("1"), AssignTaskCmd("1", "kermit"))).within()

    assertThat(engine.requests.filter { it.startsWith("job") }).hasSize(1)
    inOrder(client) {
      verify(client).setVariables(1001, mapOf("a" to 2))
      verify(client).deleteVariable(1001, "b")
      verify(client).deleteVariable(1001, "a")
      verify(client).assignJob(1, null)
      verify(client).assignJob(1, "kermit")
    }
    application.look(2)
    assertThat(tasks.all.map { it.information.reason to it.payload }).containsExactly("create" to mapOf("a" to 1, "b" to 1), "update" to emptyMap())
  }

  @Test
  fun `a composite without a part does nothing`() {
    delivered()
    engine.requests.clear()

    update(composite()).within()
    update(composite(composite(), UpdatePayloadTaskCmd("1", emptyMap()))).within()

    assertThat(engine.requests).isEmpty()
  }

  @Test
  fun `a composite that fails in the middle says what was done before, without a value or a person`() {
    val tasks = deliveredWith(mapOf("a" to 1, "b" to 1))
    whenever(client.deleteVariable(1001, "b")).doThrow(refused(400))

    val failure = update(
      composite(AssignTaskCmd("1", "kermit"), UpdatePayloadTaskCmd("1", mapOf("c" to "secret")), DeletePayloadTaskCmd("1", listOf("a", "b")), UnassignTaskCmd("1"))
    ).failure()

    assertThat(failure).isInstanceOf(ZenBpmException.Permanent::class.java)
      .hasMessageContainingAll("400", "Done before that and not undone: the assignee was changed, 'c' set, 'a' deleted")
      .hasMessageNotContainingAny("kermit", "secret", "'b' deleted")
    verify(client, never()).assignJob(1, null)
    application.look()
    assertThat(tasks.all.last().payload).isEqualTo(mapOf("b" to 1, "c" to "secret"))
  }

  @Test
  fun `a composite whose first part fails says nothing of a part before it`() {
    delivered()
    whenever(client.assignJob(any(), anyOrNull())).doThrow(refused(400))

    assertThat(update(composite(AssignTaskCmd("1", "kermit"), UnassignTaskCmd("1"))).failure()).hasMessageNotContaining("before that")
  }

  @Test
  fun `a composite with a value that cannot be written as JSON does nothing`() {
    deliveredWith(emptyMap())
    val bad = mapOf("bad" to Any())
    whenever(client.requireWritable(bad)).doThrow(IllegalArgumentException("The variables [bad] cannot be written as JSON."))

    assertThat(update(composite(AssignTaskCmd("1", "kermit"), UpdatePayloadTaskCmd("1", bad))).failure()).isInstanceOf(IllegalArgumentException::class.java)

    verify(client, never()).assignJob(any(), anyOrNull())
  }

  @Test
  fun `a composite with a variable of a single iteration does nothing`() {
    deliveredWith(mapOf("item" to 1), ProcessType.MULTI_INSTANCE)

    assertThat(update(composite(AssignTaskCmd("1", "kermit"), DeletePayloadTaskCmd("1", listOf("item")))).failure()).isInstanceOf(UnsupportedOperationException::class.java)

    verify(client, never()).assignJob(any(), anyOrNull())
  }

  // Without a delivery of the adapter

  @Test
  fun `without looks a task is changed all the same, and nothing is remembered`() {
    engine.pages = listOf((1L..50L).map { userTask(it, variables = mapOf("a" to 1)) })

    (1L..50L).forEach {
      update(AssignTaskCmd("$it", "kermit")).within()
      update(UpdatePayloadTaskCmd("$it", mapOf("b" to 1))).within()
      update(DeletePayloadTaskCmd("$it", listOf("a"))).within()
    }

    verify(client, times(50)).setVariables(any(), any())
    verify(client, times(50)).deleteVariable(any(), any())
    assertThat(application.openTasks.isEmpty).isTrue()
  }

  @Test
  fun `a variable that was deleted before the first delivery is not in it`() {
    engine.pages = listOf(listOf(userTask(1, variables = mapOf("a" to 1))))
    // The delivery looks because of somebody else's subscription.
    application.subscribe(Tasks(), "another-element")
    application.look()

    delete("a").within()
    application.look()
    val tasks = Tasks().also { application.subscribe(it) }
    application.look(2)

    assertThat(tasks.all.single().let { it.information.reason to it.payload }).isEqualTo("create" to emptyMap<String, Any?>())
  }

  @Test
  fun `a deletion that is answered after the task ended hides nothing of the task that comes again`() {
    val tasks = deliveredWith(mapOf("mapped" to 1))
    whenever(client.deleteVariable(1001, "mapped")).doAnswer {
      row = emptyMap()
      application.completion.completeTaskByError(CompleteTaskByErrorCmd("1", "nobody-catches-it", null)).within()
      true
    }

    delete("mapped").within()
    engine.pages = listOf(listOf(userTask(1, variables = mapOf("mapped" to 2))))
    application.ahead = Duration.ofSeconds(2)
    application.look()

    assertThat(tasks.reasons).containsExactly("create", "create")
    assertThat(tasks.all.last().payload).isEqualTo(mapOf("mapped" to 2))
  }

  @Test
  fun `what was deleted stays deleted when the task has ended, for whoever keeps all tasks`() {
    val open = OpenUserTasks(ConcurrentSubscriptionRepository(), keepsAll = true)
    val calls = engine.commands.calls
    val snapshots = TaskSnapshots(calls, JobEnricher(calls), open)
    var state = JobState.ACTIVE
    engine.job = { userTask(it, state = state, variables = mapOf("amount" to 1, "obsolete" to true)) }

    ZenBpmUserTaskModificationApiImpl(engine.commands, open).update(DeletePayloadTaskCmd("1", listOf("obsolete"))).within()
    ZenBpmUserTaskCompletionApiImpl(engine.commands, open).completeTask(CompleteTaskCmd("1")).within()
    state = JobState.COMPLETED

    assertThat(snapshots.payloadOf("1")).isEqualTo(mapOf("amount" to 1))
  }
}
