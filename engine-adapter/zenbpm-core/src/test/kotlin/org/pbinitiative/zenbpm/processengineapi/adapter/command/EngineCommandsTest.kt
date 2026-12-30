/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.ExecutionModeAware
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.Readiness
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

internal class EngineCommandsTest {

  private val client = mock<ZenBpmRestClient>()
  private val executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("command-", 0).factory())
  private val commands = EngineCommands(client, ZenBpmCommandRetry(), executor)

  @AfterEach
  fun shutdown() {
    executor.shutdownNow()
  }

  @ParameterizedTest
  @EnumSource(names = ["DEFAULT", "ASYNC"])
  fun `a command runs on the executor and does not hold the caller`(mode: ExecutionMode) {
    val returned = CountDownLatch(1)

    val future = commands.execute(command(mode), { Thread.currentThread() }) { preparedOn ->
      check(returned.await(LIMIT, TimeUnit.SECONDS))
      preparedOn to Thread.currentThread()
    }
    returned.countDown()

    val (preparedOn, ranOn) = future.get(LIMIT, TimeUnit.SECONDS)
    assertThat(preparedOn).isSameAs(Thread.currentThread())
    assertThat(ranOn.name).startsWith("command-")
  }

  @Test
  fun `a synchronous command runs on the thread of the caller and has ended when the call returns`() {
    val future = commands.execute(command(ExecutionMode.SYNC), { }) { Thread.currentThread() }

    assertThat(future).isCompletedWithValue(Thread.currentThread())
  }

  @Test
  fun `a preflight check is refused before anything happens`() {
    val done = mutableListOf<String>()

    assertThatThrownBy { commands.execute(command(ExecutionMode.PREFLIGHT_CHECK), { done += "prepared" }) { done += "worked" } }
      .isInstanceOf(UnsupportedOperationException::class.java)
      .hasMessageContaining("PREFLIGHT_CHECK")

    assertThat(done).isEmpty()
    verifyNoInteractions(client)
  }

  @ParameterizedTest
  @EnumSource(names = ["PREFLIGHT_CHECK"], mode = EnumSource.Mode.EXCLUDE)
  fun `what is wrong with a command is thrown by the call in every mode`(mode: ExecutionMode) {
    val refusal = IllegalArgumentException("wrong")
    val worked = CountDownLatch(1)

    assertThatThrownBy { commands.execute(command(mode), { throw refusal }) { _: Unit -> worked.countDown() } }.isSameAs(refusal)

    assertThat(worked.await(100, TimeUnit.MILLISECONDS)).isFalse()
  }

  /** `supplyAsync` and `failedFuture` differ here: a callback of the first would see a [CompletionException]. */
  @ParameterizedTest
  @EnumSource(names = ["PREFLIGHT_CHECK"], mode = EnumSource.Mode.EXCLUDE)
  fun `what fails later fails the future with the exception itself in every mode`(mode: ExecutionMode) {
    listOf(IllegalStateException("later"), StackOverflowError("an error as well")).forEach { failure ->
      val future = commands.execute(command(mode), { }) { throw failure }

      assertThatThrownBy { future.get(LIMIT, TimeUnit.SECONDS) }.isInstanceOf(ExecutionException::class.java).cause().isSameAs(failure)
      assertThatThrownBy { future.join() }.isInstanceOf(CompletionException::class.java).cause().isSameAs(failure)
      assertThat(future.handle { _: Any?, seen -> seen }.join()).isSameAs(failure)
    }
  }

  @Test
  fun `a command the executor does not take fails the future`() {
    val ended = EngineCommands(client, ZenBpmCommandRetry(), Executor { throw RejectedExecutionException("ended") })

    val future = ended.execute(command(ExecutionMode.DEFAULT), { }) { }

    assertThat(future.exceptionNow()).isInstanceOf(RejectedExecutionException::class.java)
  }

  /** As with `supplyAsync`. */
  @Test
  fun `a command that is cancelled before it begins does nothing`() {
    val waiting = mutableListOf<Runnable>()
    val done = mutableListOf<String>()

    val future = EngineCommands(client, ZenBpmCommandRetry(), waiting::add).execute(command(), { }) { done += "worked" }
    assertThat(future.cancel(false)).isTrue()
    waiting.single().run()

    assertThat(done).isEmpty()
    assertThat(future).isCancelled()
  }

  @Test
  fun `a callback may wait for a command of its own`() {
    // more than a machine has processors, so that the threads of a bounded pool would all wait
    val outer = (1..200).map {
      commands.execute(command(), { }) { }.thenApply { commands.execute(command(), { }) { "inner" }.get(LIMIT, TimeUnit.SECONDS) }
    }

    outer.forEach { assertThat(it.get(LIMIT, TimeUnit.SECONDS)).isEqualTo("inner") }
  }

  @Test
  fun `what was prepared for a command that never runs is handed back`() {
    val handedBack = mutableListOf<String>()
    val queued = mutableListOf<Runnable>()
    val work: EngineCalls.(String) -> Unit = { handedBack += "ran" }

    EngineCommands(client, ZenBpmCommandRetry()) { throw RejectedExecutionException() }.execute(command(), { "refused" }, handedBack::add, work)
    val waiting = EngineCommands(client, ZenBpmCommandRetry(), queued::add)
    waiting.execute(command(), { "cancelled" }, handedBack::add, work).cancel(false)
    waiting.execute(command(), { "not cancelled" }, handedBack::add, work)
    queued.forEach(Runnable::run)

    assertThat(handedBack).containsExactly("refused", "cancelled", "ran")
  }

  @Test
  fun `a call is repeated while the engine cannot be asked`() {
    doThrow(unavailable()).doReturn(READY).whenever(client).ready()

    val future = commands.execute(command(), { }) { call { ready() } }

    assertThat(future.get(LIMIT, TimeUnit.SECONDS)).isSameAs(READY)
    verify(client, times(2)).ready()
  }

  @Test
  fun `a call about a job is not repeated after its lock`() {
    doThrow(unavailable()).whenever(client).ready()

    assertThatThrownBy { commands.calls.call({ Instant.now() }) { ready() } }.isInstanceOf(ZenBpmException.Unavailable::class.java)

    verify(client).ready()
  }

  @Test
  fun `a read is made again until its answer is found, and no longer than its time`() {
    whenever(client.ready()).doReturn(NOT_READY, NOT_READY, READY)
    val found = commands.execute(command(), { }) { readUntil(Duration.ofSeconds(LIMIT), { ready() }) { it.ready } }
    assertThat(found.get(LIMIT, TimeUnit.SECONDS)).isSameAs(READY)

    whenever(client.ready()).doReturn(NOT_READY)
    val notFound = commands.execute(command(), { }) { readUntil(Duration.ofMillis(100), { ready() }) { it.ready } }
    assertThat(notFound.get(LIMIT, TimeUnit.SECONDS)).isSameAs(NOT_READY)
  }

  /** The time of a read is for a node that lags behind. An engine that cannot be asked gets the time every call has. */
  @Test
  fun `a read whose time is over is still repeated while the engine cannot be asked`() {
    doThrow(unavailable()).doThrow(unavailable()).doReturn(READY).whenever(client).ready()

    val future = commands.execute(command(), { }) { readUntil(Duration.ZERO, { ready() }) { it.ready } }

    assertThat(future.get(LIMIT, TimeUnit.SECONDS)).isSameAs(READY)
  }

  private fun unavailable() = ZenBpmException.Unavailable("got no answer", "GET", "/", null)

  // The commands of the Process Engine API cannot name a mode, see decision 41 in the repository's DECISIONS.md.
  private fun command(mode: ExecutionMode = ExecutionMode.DEFAULT) = object : ExecutionModeAware {
    override fun executionMode() = mode
  }

  private companion object {
    const val LIMIT = 10L
    val READY = Readiness(true, emptyList())
    val NOT_READY = Readiness(false, listOf("no leader"))
  }
}
