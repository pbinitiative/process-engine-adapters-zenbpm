/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.testing.config.ProcessTestPollingConfiguration
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import java.time.Duration

internal class EventuallyTest {

  private var looks = 0
  private var attempts = 0

  @Test
  fun `what becomes true late holds, and each attempt looks for user tasks first`() {
    val value = eventually(Duration.ofSeconds(30)) {
      assertThat(looks).isEqualTo(++attempts)
      if (attempts < 4) Finding.NotYet { "Attempt $attempts." } else Finding.Holds("done")
    }

    assertThat(value).isEqualTo("done")
    assertThat(attempts).isEqualTo(4)
  }

  @Test
  fun `what never becomes true fails when the time is over and not before, with its last reason`() {
    val begun = System.nanoTime()
    var last = 0L

    assertThatThrownBy {
      eventually(Duration.ofMillis(300)) {
        last = System.nanoTime()
        attempts++
        Finding.NotYet { "Attempt $attempts." }
      }
    }.isInstanceOf(AssertionError::class.java).hasMessage("Attempt $attempts. That was so for PT0.3S.")

    assertThat(attempts).isGreaterThan(1)
    // The last attempt is the one that counts.
    assertThat(Duration.ofNanos(last - begun)).isGreaterThanOrEqualTo(Duration.ofMillis(300))
  }

  @Test
  fun `a pause that is longer than the time does not cost the last attempt`() {
    assertThatThrownBy {
      Eventually(ProcessTestPollingConfiguration(Duration.ofHours(1), Duration.ofMillis(50))) { }.invoke {
        attempts++
        Finding.NotYet { "No." }
      }
    }.isInstanceOf(AssertionError::class.java)

    assertThat(attempts).isEqualTo(2)
  }

  @Test
  fun `what can never become true fails at once`() {
    assertThatThrownBy {
      eventually(Duration.ofHours(1)) {
        attempts++
        Finding.Never { "It is over." }
      }
    }.isInstanceOf(AssertionError::class.java).hasMessage("It is over.")

    assertThat(attempts).isEqualTo(1)
  }

  @Test
  fun `an engine that is away for a moment is asked again, and is the reason when it stays away`() {
    val away = ZenBpmException.Unavailable("got no answer", "GET", "/v1/jobs", null)

    assertThat(eventually(Duration.ofSeconds(30)) { if (++attempts < 3) throw away else Finding.Holds(attempts) }).isEqualTo(3)

    assertThatThrownBy { eventually(Duration.ofMillis(50)) { throw away } }.isInstanceOf(AssertionError::class.java).hasMessageContaining("got no answer").hasCause(away)
  }

  @Test
  fun `a refusal and a mistake of the test are thrown at once, as they are`() {
    listOf(ZenBpmException.Permanent("no", "GET", "/v1/jobs", 400), IllegalStateException("The predicate of the test failed.")).forEach { failure ->
      attempts = 0

      assertThatThrownBy {
        eventually(Duration.ofHours(1)) {
          attempts++
          throw failure
        }
      }.isSameAs(failure)

      assertThat(attempts).isEqualTo(1)
    }
  }

  @Test
  fun `an interrupt ends the wait and is kept`() {
    Thread.currentThread().interrupt()

    assertThatThrownBy { eventually(Duration.ofHours(1)) { Finding.NotYet { "No." } } }.isInstanceOf(AssertionError::class.java).hasMessageContaining("interrupted").hasMessageContaining("No.")

    assertThat(Thread.interrupted()).isTrue()
  }

  private fun <T> eventually(timeout: Duration, attempt: () -> Finding<T>): T =
    Eventually(ProcessTestPollingConfiguration(Duration.ofMillis(10), timeout)) { looks++ }.invoke(attempt)
}
