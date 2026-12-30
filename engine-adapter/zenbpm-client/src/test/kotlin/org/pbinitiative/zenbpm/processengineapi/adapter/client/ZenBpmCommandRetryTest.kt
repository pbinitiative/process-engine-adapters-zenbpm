/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/** On a clock that only the pauses move. */
internal class ZenBpmCommandRetryTest {

  private val start = Instant.parse("2026-01-01T00:00:00Z")
  private val clock = ClockOfPauses(start)
  private val now get() = clock.now
  private val pauses = mutableListOf<Duration>()
  private val retry = ZenBpmCommandRetry(Duration.ofSeconds(30), clock) {
    pauses += it
    clock.pass(it)
  }
  private var attempts = 0

  @Test
  fun `a call is repeated until it succeeds, with pauses that double up to a second`() {
    val answer = retry.call { if (++attempts < 9) throw UNAVAILABLE else "done" }

    assertThat(answer).isEqualTo("done")
    assertThat(pauses.map { it.toMillis() }).containsExactly(50, 100, 200, 400, 800, 1000, 1000, 1000)
  }

  @Test
  fun `it is given up when the time is over, with the last failure`() {
    assertThatThrownBy { retry.call { attempts++; throw UNAVAILABLE } }.isSameAs(UNAVAILABLE)

    assertThat(now).isBetween(start.plusSeconds(28), start.plusSeconds(30))
    assertThat(attempts).isEqualTo(pauses.size + 1)
  }

  @Test
  fun `no attempt begins after the lock of the job lapsed`() {
    assertThatThrownBy { retry.call({ start.plusMillis(351) }) { attempts++; throw UNAVAILABLE } }.isSameAs(UNAVAILABLE)

    assertThat(now).isEqualTo(start.plusMillis(350))
    assertThat(attempts).isEqualTo(4)
  }

  @Test
  fun `no attempt begins when the pause before it took longer than it should`() {
    val slow = ZenBpmCommandRetry(Duration.ofSeconds(30), clock) { clock.pass(it.plusSeconds(40)) }

    assertThatThrownBy { slow.call { attempts++; throw UNAVAILABLE } }.isSameAs(UNAVAILABLE)

    assertThat(attempts).isEqualTo(1)
  }

  @Test
  fun `no attempt begins when the lock was lost during the pause`() {
    var lockEnd = start.plusSeconds(20)
    val losing = ZenBpmCommandRetry(Duration.ofSeconds(30), clock) {
      clock.pass(it)
      lockEnd = now
    }

    assertThatThrownBy { losing.call({ lockEnd }) { attempts++; throw UNAVAILABLE } }.isSameAs(UNAVAILABLE)

    assertThat(attempts).isEqualTo(1)
  }

  @Test
  fun `the first attempt is made without a look at the lock`() {
    assertThat(retry.call({ start.minusSeconds(1) }) { "done" }).isEqualTo("done")
  }

  @Test
  fun `a lock that was extended meanwhile lets the call go on`() {
    val answer = retry.call({ now.plusMillis(2000) }) { if (++attempts < 9) throw UNAVAILABLE else "done" }

    assertThat(answer).isEqualTo("done")
  }

  @Test
  fun `nothing but an engine that could not be asked is repeated`() {
    val others = listOf(
      ZenBpmException.Gone("", "GET", "/", 404),
      ZenBpmException.NotWaiting("", "GET", "/", 404),
      ZenBpmException.LockLost("", "GET", "/", 409),
      ZenBpmException.Permanent("", "GET", "/", 500),
      ZenBpmException.OutcomeUnknown("", "GET", "/", null),
      IllegalStateException(),
    )

    others.forEach { failure -> assertThatThrownBy { retry.call { throw failure } }.isSameAs(failure) }
    others.forEach { failure -> assertThatThrownBy { retry.readUntil(Duration.ofSeconds(9), { throw failure }) { true } }.isSameAs(failure) }
    assertThat(pauses).isEmpty()
  }

  @Test
  fun `an interrupt ends the repetition and stays with the thread`() {
    val interrupted = ZenBpmCommandRetry(Duration.ofSeconds(30))
    try {
      Thread.currentThread().interrupt()

      assertThatThrownBy { interrupted.call { attempts++; throw UNAVAILABLE } }.isSameAs(UNAVAILABLE)

      assertThat(Thread.interrupted()).isTrue()
      Thread.currentThread().interrupt()
      assertThat(interrupted.readUntil(Duration.ofSeconds(30), { 1 }) { it == 2 }).isEqualTo(1)
      assertThat(Thread.interrupted()).isTrue()
      assertThat(attempts).isEqualTo(1)
    } finally {
      Thread.interrupted()
    }
  }

  @Test
  fun `a read is made again until it finds what was written`() {
    val answers = ArrayDeque(listOf(null, null, "written", "later"))

    assertThat(retry.readUntil(Duration.ofSeconds(1), { answers.removeFirst() }) { it != null }).isEqualTo("written")
    assertThat(pauses.map { it.toMillis() }).containsExactly(50, 100)
  }

  @Test
  fun `a read that finds nothing gives its last answer when the time is over`() {
    assertThat(retry.readUntil(Duration.ofSeconds(2), { ++attempts }) { false }).isEqualTo(attempts)

    assertThat(now).isEqualTo(start.plusSeconds(2))
    assertThat(pauses.last().toMillis()).isEqualTo(450)
    assertThat(attempts).isEqualTo(pauses.size + 1)
  }

  @Test
  fun `a read survives an engine that cannot be asked for a while, and fails when that lasts`() {
    assertThat(retry.readUntil(Duration.ofSeconds(1), { if (++attempts < 3) throw UNAVAILABLE else "a" }) { it == "a" }).isEqualTo("a")

    assertThatThrownBy { retry.readUntil(Duration.ofSeconds(1), { throw UNAVAILABLE }) { true } }.isSameAs(UNAVAILABLE)
  }

  @Test
  fun `a message is published again until something waits for it`() {
    val answer = retry.untilSomethingWaits(Duration.ofSeconds(1)) { if (++attempts < 4) throw NOT_WAITING else "taken" }

    assertThat(answer).isEqualTo("taken")
    assertThat(pauses.map { it.toMillis() }).containsExactly(50, 100, 200)
  }

  @Test
  fun `without a window a message is published once, and its failure is passed on as it is`() {
    assertThatThrownBy { retry.untilSomethingWaits(Duration.ZERO) { attempts++; throw NOT_WAITING } }.isSameAs(NOT_WAITING)

    assertThat(attempts).isEqualTo(1)
    assertThat(pauses).isEmpty()
  }

  @Test
  fun `the last message is published when the window closes, and its failure says how many there were`() {
    val answers = mutableListOf<ZenBpmException>()

    assertThatThrownBy {
      retry.untilSomethingWaits(Duration.ofSeconds(2)) { throw ZenBpmException.NotWaiting("answer ${++attempts}", "POST", "/", 404).also(answers::add) }
    }
      .isInstanceOf(ZenBpmException.NotWaiting::class.java)
      .hasMessageContaining("answer $attempts. This was attempt $attempts.")
      .cause().isSameAs(answers.last())

    assertThat(now).isEqualTo(start.plusSeconds(2))
    assertThat(pauses.last().toMillis()).isEqualTo(450)
    assertThat(attempts).isEqualTo(pauses.size + 1)
  }

  @Test
  fun `every other failure closes the window, and does not hide that there were messages before`() {
    val others = listOf(
      ZenBpmException.Permanent("", "POST", "/", 500),
      ZenBpmException.OutcomeUnknown("", "POST", "/", null),
      UNAVAILABLE,
    )

    others.forEach { failure ->
      assertThatThrownBy { retry.untilSomethingWaits(Duration.ofSeconds(9)) { throw failure } }.isSameAs(failure)
    }
    assertThat(pauses).isEmpty()

    others.forEach { failure ->
      attempts = 0
      assertThatThrownBy { retry.untilSomethingWaits(Duration.ofSeconds(9)) { throw if (++attempts < 3) NOT_WAITING else failure } }
        .hasSameClassAs(failure)
        .hasMessageContaining("This was attempt 3.")
        .hasCause(failure)
      assertThat(attempts).isEqualTo(3)
    }
  }

  /** An attempt that waited for the engine to come back. */
  @Test
  fun `no message is published after an attempt that outlasted the window`() {
    assertThatThrownBy {
      retry.untilSomethingWaits(Duration.ofSeconds(9)) {
        attempts++
        clock.pass(Duration.ofSeconds(10))
        throw NOT_WAITING
      }
    }.isSameAs(NOT_WAITING)

    assertThat(attempts).isEqualTo(1)
  }

  /** Asked behind the pause, which is when the next message would go out. */
  @Test
  fun `no message is published for a sender who gave up`() {
    assertThatThrownBy { retry.untilSomethingWaits(Duration.ofSeconds(9), givenUp = { pauses.size == 2 }) { attempts++; throw NOT_WAITING } }
      .isInstanceOf(ZenBpmException.NotWaiting::class.java)

    assertThat(attempts).isEqualTo(2)
  }

  @Test
  fun `an interrupt closes the window and stays with the thread`() {
    try {
      Thread.currentThread().interrupt()

      assertThatThrownBy { ZenBpmCommandRetry().untilSomethingWaits(Duration.ofSeconds(30)) { attempts++; throw NOT_WAITING } }.isSameAs(NOT_WAITING)

      assertThat(attempts).isEqualTo(1)
      assertThat(Thread.interrupted()).isTrue()
    } finally {
      Thread.interrupted()
    }
  }

  private companion object {
    val NOT_WAITING = ZenBpmException.NotWaiting("nothing waits", "POST", "/", 404)
    val UNAVAILABLE = ZenBpmException.Unavailable("no answer", "GET", "/", null)
  }
}
