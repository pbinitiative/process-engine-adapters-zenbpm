/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.AssignTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangeAssignmentModifyTaskCmd.UnassignTaskCmd
import dev.bpmcrafters.processengineapi.task.ModifyTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ListedTasks.Companion.userTask
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

@Timeout(60)
internal class ZenBpmUserTaskModificationApiImplTest {

  private val engine = ListedTasks()
  private val application = UserTaskApplication(engine.commands, "user-task-type")
  private val client = engine.client

  @AfterEach
  fun close() {
    application.close()
    engine.close()
  }

  private fun update(cmd: ModifyTaskCmd): CompletableFuture<Empty> = application.modification.update(cmd)

  private fun CompletableFuture<*>.within() = get(10, TimeUnit.SECONDS)

  private fun CompletableFuture<*>.failure(): Throwable = runCatching { within() }.exceptionOrNull().let { checkNotNull((it as ExecutionException).cause) }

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
}
