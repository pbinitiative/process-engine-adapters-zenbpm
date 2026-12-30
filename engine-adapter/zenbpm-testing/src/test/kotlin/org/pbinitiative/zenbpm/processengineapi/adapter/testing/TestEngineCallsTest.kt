/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

/** What the calls make of an answer. The answers of an engine itself are in [ZenBpmProcessTestContextIT]. */
internal class TestEngineCallsTest {

  @ParameterizedTest
  @CsvSource("PT5M, PT300S", "PT0.001S, PT1S", "PT59.000000001S, PT60S", "PT60S, PT60S", "P2D, PT172800S")
  fun `a duration is sent in whole seconds, rounded up`(duration: Duration, sent: String) {
    FakeEngine(200, "{}").use { engine ->
      TestEngineCalls(engine.address).use { it.advanceTimers(duration) }

      assertThat(engine.requests).containsExactly("/system/v1/timers/advance" to """{"duration":"$sent"}""")
    }
  }

  @Test
  fun `an engine that does not run in test mode is told apart, with the setting that is missing`() {
    assertThat(failure(FakeEngine(403, """{"code":"FORBIDDEN"}"""))).contains("CLUSTER_ENGINE_TEST_MODE=true", "403", "FORBIDDEN").doesNotContain("moved some")
  }

  @Test
  fun `an advance that broke off says that some timers moved, and another refusal that none did`() {
    assertThat(failure(FakeEngine(500, """{"code":"ADVANCE_INCOMPLETE"}"""))).contains("moved some of its timers and not all")
    assertThat(failure(FakeEngine(503, """{"code":"UNAVAILABLE"}"""))).contains("did not move its timers", "503", "UNAVAILABLE")
  }

  @Test
  fun `an advance without an answer says that the timers may have moved, and is not sent again`() {
    val engine = FakeEngine { }

    assertThat(failure(engine)).contains("may have moved", "not repeated")

    assertThat(engine.requests).hasSize(1)
  }

  @Test
  fun `an advance waits longer than another call, and not forever`() {
    val answered = FakeEngine {
      Thread.sleep(700)
      it.sendResponseHeaders(200, -1)
    }
    answered.use { engine ->
      TestEngineCalls(engine.address, advanceTimeout = Duration.ofSeconds(30)).use { calls -> assertThatCode { calls.advanceTimers(Duration.ofSeconds(1)) }.doesNotThrowAnyException() }
      TestEngineCalls(engine.address, advanceTimeout = Duration.ofMillis(100)).use { calls -> assertThatThrownBy { calls.advanceTimers(Duration.ofSeconds(1)) }.hasMessageContaining("may have moved") }
    }
  }

  @Test
  fun `an engine that is not there has moved nothing`() {
    val gone = FakeEngine(200).also { it.close() }

    assertThat(failure(gone)).contains("were not moved", "could not be reached")
  }

  @ParameterizedTest
  @ValueSource(ints = [204, 404, 409])
  fun `an instance that is cancelled, has ended or never was needs nothing more`(status: Int) {
    FakeEngine(status, if (status == 204) "" else "{}").use { engine ->
      assertThat(TestEngineCalls(engine.address).use { it.cancel(42) }).isNull()

      assertThat(engine.requests.map { it.first }).containsExactly("/v1/process-instances/42/cancel")
    }
  }

  @Test
  fun `an instance that may still be active is reported and not thrown`() {
    FakeEngine(500, "it is not a root process").use { engine ->
      assertThat(TestEngineCalls(engine.address).use { it.cancel(42) }).contains("500", "it is not a root process")
    }
    val gone = FakeEngine(204).also { it.close() }
    assertThat(TestEngineCalls(gone.address).use { it.cancel(42) }).contains("did not answer")
  }

  private fun failure(engine: FakeEngine): String = engine.use {
    TestEngineCalls(it.address).use { calls -> checkNotNull(runCatching { calls.advanceTimers(Duration.ofMinutes(5)) }.exceptionOrNull() as? IllegalStateException).message!! }
  }
}
