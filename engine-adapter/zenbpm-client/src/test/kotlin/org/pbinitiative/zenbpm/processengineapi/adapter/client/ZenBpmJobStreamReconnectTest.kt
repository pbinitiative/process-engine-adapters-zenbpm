/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import io.grpc.Status
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalJobStreamEngine.Companion.job
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalJobStreamEngine.OpenCall
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** How the job stream comes back, at a server that ends calls. An engine that restarts is in [ZenBpmJobStreamReconnectIT]. */
@Timeout(120)
internal class ZenBpmJobStreamReconnectTest {

  private val lock = Duration.ofSeconds(5)
  private val jobs = ReceivedJobs()

  /** Remembers for how many failures a pause was asked, and makes a short one. */
  private class ShortPauses(
    private val pause: Duration = Duration.ofMillis(20),
    headersWithin: Duration = Duration.ofSeconds(20),
    stableAfter: Duration = Duration.ofSeconds(30),
  ) : Backoff(headersWithin = headersWithin, stableAfter = stableAfter) {
    val failures: MutableList<Int> = CopyOnWriteArrayList()

    override fun pause(failures: Int): Duration = pause.also { this.failures += failures }
  }

  @Test
  fun `it opens again and subscribes what is subscribed by then`() {
    LocalJobStreamEngine().use { engine ->
      stream(engine, ShortPauses(Duration.ofMillis(500))).use { stream ->
        stream.subscribe("a", lock, 1)
        stream.subscribe("b", lock, 1)
        stream.open(jobs)
        eventually { stream.state == JobStreamState.Connected }

        engine.calls[0].end(Status.UNAVAILABLE.withDescription("the engine stops"))
        eventually { stream.state is JobStreamState.Down }
        val down = stream.state as JobStreamState.Down
        stream.subscribe("a", lock, 7)
        stream.unsubscribe("b")
        stream.subscribe("c", lock, 1)

        eventually { stream.state == JobStreamState.Connected && engine.calls[1].requests.size == 2 }
        assertThat(engine.calls[1].subscriptions).containsExactly("+a/5000/7", "+c/5000/1")
        assertThat(down.reason).isEqualTo("UNAVAILABLE: the engine stops")
        assertThat(down.attempts).isZero()

        engine.calls[1].deliver(job(1))
        eventually { jobs.all.isNotEmpty() }
      }
    }
  }

  @Test
  fun `a call the engine ends without an error is opened again as well`() {
    LocalJobStreamEngine().use { engine ->
      stream(engine, ShortPauses(Duration.ofMillis(500))).use { stream ->
        stream.open(jobs)
        eventually { stream.state == JobStreamState.Connected }

        engine.calls[0].end(Status.OK)

        eventually { (stream.state as? JobStreamState.Down)?.reason == "the engine ended the call" }
        eventually { engine.calls.size == 2 && stream.state == JobStreamState.Connected }
      }
    }
  }

  @Test
  fun `the pauses grow while calls fail or do not last, and begin again after one that delivered a job`() {
    LocalJobStreamEngine().use { engine ->
      val pauses = ShortPauses()
      stream(engine, pauses).use { stream ->
        stream.open(jobs)
        fun endCall(number: Int, before: (OpenCall) -> Unit = {}) {
          eventually { engine.calls.size == number && stream.state == JobStreamState.Connected }
          before(engine.calls[number - 1])
          engine.calls[number - 1].end(Status.UNAVAILABLE)
          eventually { pauses.failures.size == number }
        }

        endCall(1)
        endCall(2)
        endCall(3)
        endCall(4) {
          it.deliver(job(1))
          eventually { jobs.all.isNotEmpty() }
        }
        endCall(5)

        assertThat(pauses.failures).containsExactly(1, 2, 3, 1, 2)
      }
    }
  }

  @Test
  fun `the pauses begin again after a call that lasted`() {
    LocalJobStreamEngine().use { engine ->
      val pauses = ShortPauses(stableAfter = Duration.ofMillis(300))
      stream(engine, pauses).use { stream ->
        stream.open(jobs)
        eventually { engine.calls.size == 1 && stream.state == JobStreamState.Connected }
        engine.calls[0].end(Status.UNAVAILABLE)
        eventually { engine.calls.size == 2 && stream.state == JobStreamState.Connected }
        Thread.sleep(400)
        engine.calls[1].end(Status.UNAVAILABLE)
        eventually { pauses.failures.size == 2 }

        assertThat(pauses.failures).containsExactly(1, 1)
      }
    }
  }

  @Test
  fun `a refused client id is tried again until it is taken, and reported once`() {
    var refusals = 0
    val answer: (OpenCall) -> Unit = { if (refusals++ < 5) it.end(Status.UNKNOWN.withDescription("already subscribed")) else it.take() }
    val log = logged {
      LocalJobStreamEngine(answer).use { engine ->
        stream(engine).use { stream ->
          stream.open(jobs)
          eventually { stream.state == JobStreamState.Connected }

          assertThat(engine.calls).hasSize(6)
        }
      }
    }
    assertThat(log.lines().filter { "ZENBPM-008" in it }).singleElement().asString().contains("'client'", "already subscribed")
    assertThat(log).doesNotContain("ZENBPM-009").contains("ZENBPM-004")
  }

  @Test
  fun `an outage is reported once, and its end`() {
    var ended = 0
    val answer: (OpenCall) -> Unit = { if (ended++ < 5) it.end(Status.UNAVAILABLE.withDescription("not yet, 'secret-token'")) else it.take() }
    val log = logged {
      LocalJobStreamEngine(answer).use { engine ->
        stream(engine, headers = mapOf("Authorization" to "Bearer secret-token")).use { stream ->
          stream.open(jobs)
          eventually { stream.state == JobStreamState.Connected }
          engine.calls.last().refuseSubscription("not for secret-token")
          eventually { stream.state is JobStreamState.Down }
        }
      }
    }
    assertThat(log.lines().filter { "ZENBPM-009" in it }).first().asString().contains("UNAVAILABLE: not yet, '***'")
    assertThat(log.lines().filter { "ZENBPM-006" in it }).singleElement().asString().contains("not for ***")
    assertThat(log.lines().filter { "ZENBPM-004" in it }).hasSize(1)
    assertThat(log).doesNotContain("secret")
  }

  @Test
  fun `the state does not repeat the value of a header the other side quotes`() {
    LocalJobStreamEngine({ it.end(Status.UNAUTHENTICATED.withDescription("no such token: secret-token")) }).use { engine ->
      stream(engine, headers = mapOf("Authorization" to "Bearer secret-token")).use { stream ->
        stream.open(jobs)
        eventually { stream.state is JobStreamState.Down }

        assertThat((stream.state as JobStreamState.Down).reason).isEqualTo("UNAUTHENTICATED: no such token: ***")
      }
    }
  }

  @Test
  fun `a call the engine does not answer is given up`() {
    var silent = true
    LocalJobStreamEngine({ if (!silent) it.take() }).use { engine ->
      stream(engine, ShortPauses(headersWithin = Duration.ofMillis(200))).use { stream ->
        stream.open(jobs)
        eventually { engine.calls.size >= 3 }
        val down = stream.state as JobStreamState.Down
        assertThat(down.attempts).isPositive()
        assertThat(down.reason).contains("PT0.2S")
        eventually { engine.calls.first().ended }

        silent = false
        eventually { stream.state == JobStreamState.Connected }
      }
    }
  }

  @Test
  fun `a subscription the engine refuses opens the call again, with every subscription`() {
    LocalJobStreamEngine().use { engine ->
      stream(engine).use { stream ->
        stream.subscribe("a", lock, 1)
        stream.open(jobs)
        eventually { stream.state == JobStreamState.Connected }
        stream.subscribe("b", lock, 1)
        eventually { engine.calls[0].requests.size == 2 }

        engine.calls[0].refuseSubscription("no leader for b")

        eventually { engine.calls.size == 2 && engine.calls[1].requests.size == 2 }
        assertThat(engine.calls[1].subscriptions).containsExactly("+a/5000/1", "+b/5000/1")
        eventually { engine.calls[0].ended }
      }
    }
  }

  @Test
  fun `an engine that is not there yet is found when it comes`() {
    val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    ZenBpmJobStream(ZenBpmClientConfiguration("http://localhost:1", "localhost:$port", "client"), JacksonVariablesConverter(), ShortPauses()).use { stream ->
      stream.open(jobs)
      eventually { (stream.state as? JobStreamState.Down)?.let { it.attempts >= 3 } == true }

      LocalJobStreamEngine(port = port).use { eventually { stream.state == JobStreamState.Connected } }
    }
  }

  @Test
  fun `every attempt reaches for the engine, whatever gRPC would like to wait`() {
    ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
      val connections = AtomicInteger()
      thread {
        while (runCatching { server.accept().close() }.isSuccess) connections.incrementAndGet()
      }
      ZenBpmJobStream(ZenBpmClientConfiguration("http://localhost:1", "localhost:${server.localPort}", "client"), JacksonVariablesConverter(), ShortPauses())
        .use { stream ->
          stream.open(jobs)
          eventually { (stream.state as? JobStreamState.Down)?.let { it.attempts >= 20 } == true }
        }
      // Left to itself gRPC would have connected once or twice, and failed the other calls with what it learned then.
      assertThat(connections.get()).isGreaterThanOrEqualTo(15)
    }
  }

  @Test
  fun `closed during a pause it does not come back`() {
    LocalJobStreamEngine().use { engine ->
      val stream = stream(engine, ShortPauses(Duration.ofMillis(300)))
      stream.open(jobs)
      eventually { stream.state == JobStreamState.Connected }
      engine.calls[0].end(Status.UNAVAILABLE)
      eventually { stream.state is JobStreamState.Down }

      stream.close()

      assertThat(stream.state).isEqualTo(JobStreamState.Closed)
      eventually { threads().isEmpty() }
      Thread.sleep(600)
      assertThat(engine.calls).hasSize(1)
    }
  }

  @Test
  fun `closed while it connects it leaves no call and no thread`() {
    LocalJobStreamEngine(answer = { }).use { engine ->
      val stream = stream(engine)
      stream.open(jobs)
      eventually { engine.calls.size == 1 }

      stream.close()

      eventually { engine.calls.single().ended && threads().isEmpty() }
      assertThat(stream.state).isEqualTo(JobStreamState.Closed)
    }
  }

  @Test
  fun `closing while calls end, subscriptions change and jobs arrive leaves nothing behind`() {
    LocalJobStreamEngine().use { engine ->
      val unexpected = CopyOnWriteArrayList<Throwable>()
      repeat(50) { round ->
        val stream = stream(engine, ShortPauses(Duration.ofMillis(1)))
        stream.open(jobs)
        val threads = listOf<(Int) -> Unit>(
          { runCatching { stream.subscribe("type-$it", lock, 1) }.exceptionOrNull()?.let { e -> if (e !is IllegalStateException) unexpected += e } },
          { stream.unsubscribe("type-$it") },
          { runCatching { engine.calls.last().deliver(job(it.toLong())) } },
          { runCatching { engine.calls.last().end(Status.UNAVAILABLE) } },
        ).map { action -> thread { repeat(50, action) } }
        Thread.sleep(round % 10L)
        stream.close()
        threads.forEach { it.join() }
        assertThat(stream.state).isEqualTo(JobStreamState.Closed)
      }
      assertThat(unexpected).isEmpty()
      eventually { engine.calls.all { it.ended } && threads().isEmpty() }
    }
  }

  private fun threads() = Thread.getAllStackTraces().keys.filter { it.name == "zenbpm-job-stream" && it.isAlive }

  /** What was logged meanwhile. The logger of the tests writes to the standard error stream. */
  private fun logged(block: () -> Unit): String {
    val before = System.err
    val captured = ByteArrayOutputStream()
    System.setErr(PrintStream(captured, true))
    try {
      block()
    } finally {
      System.setErr(before)
    }
    return captured.toString().also(before::print)
  }

  private fun stream(engine: LocalJobStreamEngine, backoff: Backoff = ShortPauses(), headers: Map<String, String> = emptyMap()) =
    ZenBpmJobStream(ZenBpmClientConfiguration("http://localhost:1", engine.address, "client", headers = headers), JacksonVariablesConverter(), backoff)
}
