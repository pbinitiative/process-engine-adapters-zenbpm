/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalEngine.Companion.answering
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The wait with short pauses, and with answers no engine gives when a test wants them. */
@Timeout(60)
internal class ZenBpmEngineWaitTest {

  private val asked = AtomicInteger()
  private val notReady = answering(503, """{"status":"down","reasons":["no leader"]}""")

  /** Not ready for the first [times] questions, and then ready with a [status]. */
  private fun readyAfter(times: Int, status: String = status(COMMIT)) = LocalEngine {
    if (it.requestURI.path == "/system/status") answering(200, status)(it)
    else if (asked.incrementAndGet() <= times) notReady(it) else answering(200, "{}")(it)
  }

  private fun status(commit: String) = """{"git":{"commitId":"$commit"},"build":{"version":"v1.11.0"}}"""

  private fun LocalEngine.wait(askEvery: Duration = Duration.ofMillis(50), test: (ZenBpmEngineWait) -> Unit) = withClient {
    test(ZenBpmEngineWait(it, address, askEvery, logEvery = Duration.ofMillis(100), testedCommit = COMMIT))
  }

  @Test
  fun `it waits until the engine is ready, and says so meanwhile`() {
    readyAfter(10).use { engine ->
      val log = logged { engine.wait { it.awaitReady(Duration.ofSeconds(30)) } }

      assertThat(asked).hasValue(11)
      assertThat(log).containsSubsequence(
        "PROCESS-ENGINE-ZENBPM-012: Waiting up to PT30S for the engine at ${engine.address}", "PROCESS-ENGINE-ZENBPM-013", "not ready: no leader", "PROCESS-ENGINE-ZENBPM-013",
        "PROCESS-ENGINE-ZENBPM-014", "version v1.11.0 and commit $COMMIT",
      ).doesNotContain("PROCESS-ENGINE-ZENBPM-015")
    }
  }

  @Test
  fun `an engine that nobody reaches is waited for`() {
    LocalEngine(LocalEngine.NO_ANSWER).use { engine ->
      engine.wait { wait ->
        assertThatThrownBy { wait.awaitReady(Duration.ofMillis(500)) }.isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining(engine.address)
      }
      assertThat(engine.requests).hasSizeGreaterThan(3)
    }
  }

  @Test
  fun `the wait ends with the last answer when its time is over, and asks a last time then`() {
    LocalEngine(notReady).use { engine ->
      engine.wait { wait ->
        val begun = System.nanoTime()
        assertThatThrownBy { wait.awaitReady(Duration.ofMillis(520)) }.isInstanceOf(ZenBpmNotReadyException::class.java)
          .hasMessageContaining(engine.address).hasMessageContaining("not ready: no leader").hasMessageContaining("ended without success after PT0.5")
        assertThat(Duration.ofNanos(System.nanoTime() - begun)).isBetween(Duration.ofMillis(500), Duration.ofSeconds(5))
      }
    }
  }

  /** With a pause of an hour between two questions, only the end of the time leads to the second. */
  @Test
  fun `a time shorter than the pause between two questions is kept`() {
    LocalEngine(notReady).use { engine ->
      engine.wait(askEvery = Duration.ofHours(1)) { wait -> assertThatThrownBy { wait.awaitReady(Duration.ofMillis(300)) }.isInstanceOf(ZenBpmNotReadyException::class.java) }
      assertThat(engine.requests).hasSize(2)
    }
  }

  @Test
  fun `a wait of zero asks once`() {
    LocalEngine(notReady).use { engine ->
      engine.wait { wait -> assertThatThrownBy { wait.awaitReady(Duration.ZERO) }.isInstanceOf(ZenBpmNotReadyException::class.java) }
      assertThat(engine.requests).hasSize(1)
    }
    readyAfter(0).use { engine -> engine.wait { it.awaitReady(Duration.ZERO) } }
  }

  @ParameterizedTest
  @CsvSource("404", "401", "500", "302")
  fun `an answer that no repetition changes ends the wait at once`(status: Int) {
    LocalEngine(answering(status)).use { engine ->
      engine.wait { wait ->
        assertThatThrownBy { wait.awaitReady(Duration.ofMinutes(5)) }.isInstanceOf(ZenBpmNotReadyException::class.java)
          .hasMessageContaining("ended at once").hasMessageContaining("$status")
      }
      assertThat(engine.requests).hasSize(1)
    }
  }

  @Test
  fun `an interrupt ends the wait, and so does somebody who gives it up`() {
    LocalEngine(notReady).use { engine ->
      engine.wait { wait ->
        fun waiting(end: (Thread) -> Unit): Throwable? {
          val outcome = CompletableFuture<Throwable?>()
          val waiting = thread { outcome.complete(runCatching { wait.awaitReady(Duration.ofMinutes(5)) }.exceptionOrNull()) }
          while (engine.requests.isEmpty()) Thread.sleep(10)
          end(waiting)
          return outcome.get(30, TimeUnit.SECONDS)
        }

        assertThat(waiting { it.interrupt() }).isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("was interrupted")
        assertThat(waiting { wait.cancel() }).isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("because the application ends")
        // Also when it begins only then.
        assertThat(waiting { }).isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("because the application ends")
      }
    }
  }

  /** The engine is ready each time, so without the end of the application the wait would succeed. */
  @Test
  fun `an application that ends does not go on with its start, also when the engine is ready`() {
    readyAfter(0).use { engine ->
      engine.wait { wait ->
        wait.cancel()
        assertThatThrownBy { wait.awaitReady(Duration.ofMinutes(5)) }.isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("because the application ends")
      }
      assertThat(engine.requests).isEmpty()
    }

    val asked = CountDownLatch(1)
    val answer = CountDownLatch(1)
    LocalEngine {
      asked.countDown()
      answer.await()
      answering(200, "{}")(it)
    }.use { engine ->
      engine.wait { wait ->
        val outcome = CompletableFuture<Throwable?>()
        thread { outcome.complete(runCatching { wait.awaitReady(Duration.ofMinutes(5)) }.exceptionOrNull()) }
        asked.await()
        wait.cancel()
        answer.countDown()
        assertThat(outcome.get(30, TimeUnit.SECONDS)).isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("because the application ends")
      }
      assertThat(engine.requests).hasSize(1)
    }
  }

  /** As Spring does it: the client is closed right after the wait was given up. */
  @Test
  fun `a client that is closed because the application ends is no failure of its own`() {
    LocalEngine(notReady).use { engine ->
      engine.withClient { client ->
        val wait = ZenBpmEngineWait(client, engine.address, askEvery = Duration.ofHours(1), logEvery = Duration.ofHours(1), testedCommit = COMMIT)
        val outcome = CompletableFuture<Throwable?>()
        val waiting = thread { outcome.complete(runCatching { wait.awaitReady(Duration.ofMinutes(5)) }.exceptionOrNull()) }
        while (waiting.state != Thread.State.TIMED_WAITING || engine.requests.isEmpty()) Thread.sleep(10)
        wait.cancel()
        client.close()
        assertThat(outcome.get(30, TimeUnit.SECONDS)).isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("because the application ends")
          .hasMessageContaining("not ready: no leader")
      }
    }

    // In the moment between the look at the end and the question.
    lateinit var wait: ZenBpmEngineWait
    val closed = mock<ZenBpmRestClient> {
      on { ready() } doAnswer {
        wait.cancel()
        error("closed")
      }
    }
    wait = ZenBpmEngineWait(closed, "nowhere")
    assertThatThrownBy { wait.awaitReady(Duration.ofMinutes(5)) }.isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("because the application ends")
  }

  @Test
  fun `a client that is closed while nobody gave the wait up is not taken for the end of the application`() {
    LocalEngine(notReady).use { engine ->
      engine.withClient { client ->
        client.close()
        assertThatThrownBy { ZenBpmEngineWait(client, engine.address).awaitReady(Duration.ofMinutes(5)) }.isInstanceOf(IllegalStateException::class.java)
      }
    }
  }

  @ParameterizedTest
  @CsvSource(
    "a1c174fe0ba2, true", "A1C174FE0BA2, true", "$COMMIT, true",
    // These are the beginning of the tested commit as well, and prove nothing.
    "'', false", "a1c1, false",
    "unknown, false", "a1c174fe0ba3, false", "${COMMIT}0, false",
  )
  fun `an engine of another commit than the tested one is a warning`(commit: String, tested: Boolean) {
    readyAfter(0, status(commit)).use { engine ->
      val log = logged { engine.wait { it.awaitReady(Duration.ZERO) } }

      assertThat("PROCESS-ENGINE-ZENBPM-015" in log).isEqualTo(!tested)
      if (!tested) assertThat(log).contains("'$commit'", COMMIT)
    }
  }

  @Test
  fun `an engine that does not say which one it is keeps nobody from starting`() {
    readyAfter(0, "<html>").use { engine ->
      assertThat(logged { engine.wait { it.awaitReady(Duration.ZERO) } }).contains("PROCESS-ENGINE-ZENBPM-016").doesNotContain("PROCESS-ENGINE-ZENBPM-014")
    }
  }

  private companion object {
    const val COMMIT = "a1c174fe0ba20c19ae63fa77334af8fe79d8f7a2"
  }

  @Test
  fun `a wait that is given up while the engine says which one it is ends as given up, and says nothing of an engine that is ready`() {
    listOf(200, 500).forEach { answer ->
      val asked = CountDownLatch(1)
      val go = CountDownLatch(1)
      LocalEngine {
        if (it.requestURI.path == "/system/status") {
          asked.countDown()
          go.await(20, TimeUnit.SECONDS)
          answering(answer, status(COMMIT))(it)
        } else {
          answering(200, "{}")(it)
        }
      }.use { engine ->
        engine.wait { wait ->
          val outcome = CompletableFuture<Throwable?>()
          thread { outcome.complete(runCatching { wait.awaitReady(Duration.ZERO) }.exceptionOrNull()) }
          assertThat(asked.await(20, TimeUnit.SECONDS)).isTrue()
          wait.cancel()
          go.countDown()

          assertThat(outcome.get(20, TimeUnit.SECONDS)).describedAs("status $answer").isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining("the application ends")
        }
      }
    }
  }
}
