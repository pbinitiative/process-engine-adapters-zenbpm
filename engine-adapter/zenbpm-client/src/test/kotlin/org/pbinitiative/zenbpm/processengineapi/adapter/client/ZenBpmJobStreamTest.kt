/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.google.protobuf.ByteString
import io.grpc.Metadata
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalJobStreamEngine.Companion.job
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch

/** What the job stream sends, and what it does with a listener or a job no engine sends. The rest is in [ZenBpmJobStreamIT]. */
internal class ZenBpmJobStreamTest {

  private val lock = Duration.ofSeconds(5)
  private val jobs = ReceivedJobs()

  @Test
  fun `the call carries the client id and the fixed headers`() {
    LocalJobStreamEngine().use { engine ->
      stream(engine, headers = mapOf("Authorization" to "Bearer token")).use { stream ->
        stream.open(jobs)
        eventually { stream.state == JobStreamState.Connected }

        val headers = engine.calls.single().headers
        assertThat(headers.get(Metadata.Key.of("client_id", Metadata.ASCII_STRING_MARSHALLER))).isEqualTo("client")
        assertThat(headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER))).isEqualTo("Bearer token")
      }
    }
  }

  @Test
  fun `it is connected when the engine took the call, and not before`() {
    LocalJobStreamEngine(answer = { }).use { engine ->
      stream(engine).use { stream ->
        assertThat(stream.state).isEqualTo(JobStreamState.NotOpened)
        stream.subscribe("a", lock, 1)
        stream.open(jobs)
        // The subscription has arrived, so the call has as well.
        eventually { engine.calls.singleOrNull()?.requests?.size == 1 }
        assertThat(stream.state).isEqualTo(JobStreamState.Connecting)

        engine.calls.single().take()

        eventually { stream.state == JobStreamState.Connected }
        stream.close()
        assertThat(stream.state).isEqualTo(JobStreamState.Closed)
      }
    }
  }

  @Test
  fun `subscriptions are sent with the call and at once afterwards, and only when they change`() {
    LocalJobStreamEngine().use { engine ->
      stream(engine).use { stream ->
        stream.subscribe("a", lock, 1)
        stream.subscribe("b", lock, 1)
        stream.unsubscribe("b")
        stream.open(jobs)
        stream.subscribe("c", Duration.ofNanos(1_000_001), 2)
        stream.subscribe("a", lock, 1)
        stream.subscribe("a", lock, 3)
        stream.subscribe("a", lock.multipliedBy(2), 3)
        stream.unsubscribe("unknown")
        stream.unsubscribe("c")
        stream.unsubscribe("c")

        eventually { engine.calls.singleOrNull()?.subscriptions?.contains("-c") == true }
        assertThat(engine.calls.single().subscriptions).containsExactly("+a/5000/1", "+c/2/2", "+a/5000/3", "+a/10000/3", "-c")
      }
    }
  }

  @Test
  fun `a listener that throws and variables nobody can read do not end the call`() {
    LocalJobStreamEngine().use { engine ->
      stream(engine).use { stream ->
        stream.open { job ->
          if (job.key == 1L) error("not taken over")
          if (job.key == 4L) throw NoClassDefFoundError("missing")
          jobs(job)
        }
        eventually { stream.state == JobStreamState.Connected }

        engine.calls.single().deliver(job(1))
        engine.calls.single().deliver(job(4))
        engine.calls.single().deliver(job(2) { inputVariables = ByteString.copyFromUtf8("[1]") })
        engine.calls.single().deliver(job(3))

        eventually { jobs.all.isNotEmpty() }
        assertThat(jobs.all.map { it.key }).containsExactly(3)
        assertThat(engine.calls).hasSize(1)
        assertThat(stream.state).isEqualTo(JobStreamState.Connected)
      }
    }
  }

  @Test
  fun `what a job does not carry is null or empty, and what it carries keeps its values`() {
    LocalJobStreamEngine().use { engine ->
      stream(engine).use { stream ->
        stream.open(jobs)
        eventually { stream.state == JobStreamState.Connected }

        engine.calls.single().deliver(job(1))
        engine.calls.single().deliver(job(2) {
          listenerEventType = "start"
          deliveryToken = 7
          lockUntil = 1_700_000_000_123
          inputVariables = ByteString.copyFromUtf8("""{"a":null}""")
        })

        eventually { jobs.all.size == 2 }
        val (bare, full) = jobs.all
        assertThat(bare.listenerEventType).isNull()
        assertThat(bare.deliveryToken).isNull()
        assertThat(bare.inputVariables).isEmpty()
        assertThat(full.listenerEventType).isEqualTo("start")
        assertThat(full.deliveryToken).isEqualTo(7)
        assertThat(full.lockUntil).isEqualTo(Instant.ofEpochMilli(1_700_000_000_123))
        assertThat(full.inputVariables).isEqualTo(mapOf("a" to null))
      }
    }
  }

  @Test
  fun `a job of any size arrives`() {
    val large = "x".repeat(6 * 1024 * 1024)
    LocalJobStreamEngine().use { engine ->
      stream(engine).use { stream ->
        stream.open(jobs)
        eventually { stream.state == JobStreamState.Connected }

        engine.calls.single().deliver(job(1) { inputVariables = ByteString.copyFromUtf8("""{"a":"$large"}""") })

        eventually { jobs.all.isNotEmpty() }
        assertThat(jobs.all.single().inputVariables).isEqualTo(mapOf("a" to large))
      }
    }
  }

  @Test
  fun `a job that arrives after the stream was closed is not handed on`() {
    LocalJobStreamEngine().use { engine ->
      val stream = stream(engine)
      val handedOn = mutableListOf<WaitingJobRef>()
      stream.open {
        handedOn += it
        // The second job is on its way or here already.
        stream.close()
      }
      eventually { stream.state == JobStreamState.Connected }

      engine.calls.single().deliver(job(1))
      runCatching { engine.calls.single().deliver(job(2)) }

      eventually { stream.state == JobStreamState.Closed && engine.calls.single().ended }
      assertThat(handedOn.map { it.key }).containsExactly(1)
    }
  }

  @Test
  fun `a job whose variables were still being read when the stream was closed is not handed on`() {
    LocalJobStreamEngine().use { engine ->
      val reading = SlowConverter()
      val stream = stream(engine, variables = reading)
      stream.open(jobs)
      eventually { stream.state == JobStreamState.Connected }
      engine.calls.single().deliver(job(1) { inputVariables = ByteString.copyFromUtf8("{}") })
      reading.begun.await()
      stream.close()

      reading.goOn.countDown()

      Thread.sleep(300)
      assertThat(jobs.all).isEmpty()
    }
  }

  @Test
  fun `a job was received when it arrived, and not when its variables were read`() {
    LocalJobStreamEngine().use { engine ->
      val reading = SlowConverter()
      stream(engine, variables = reading).use { stream ->
        stream.open(jobs)
        eventually { stream.state == JobStreamState.Connected }
        engine.calls.single().deliver(job(1) { inputVariables = ByteString.copyFromUtf8("{}") })
        reading.begun.await()
        val begun = Instant.now()
        Thread.sleep(50)
        reading.goOn.countDown()

        eventually { jobs.all.isNotEmpty() }
        assertThat(jobs.all.single().receivedAt).isBeforeOrEqualTo(begun)
      }
    }
  }

  /** The first byte of a TLS connection is the type of its first record, a handshake. HTTP/2 without TLS begins with `PRI`. */
  @ParameterizedTest
  @CsvSource("true, 80", "false, 22")
  fun `the stream speaks TLS unless it was told not to`(plaintext: Boolean, firstByte: Int) {
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      ZenBpmJobStream(ZenBpmClientConfiguration("http://localhost:1", "localhost:${server.localPort}", "client", grpcPlaintext = plaintext)).use { stream ->
        stream.open(jobs)

        server.accept().use { assertThat(it.getInputStream().read()).isEqualTo(firstByte) }
      }
    }
  }

  @Test
  fun `what the engine would refuse, or take for something else, is refused here`() {
    LocalJobStreamEngine().use { engine ->
      val stream = stream(engine)
      listOf<() -> Unit>(
        { stream.subscribe(" ", lock, 1) },
        { stream.subscribe("a", Duration.ZERO, 1) },
        { stream.subscribe("a", lock, 0) },
      ).forEach { assertThatThrownBy { it() }.isInstanceOf(IllegalArgumentException::class.java) }

      stream.open(jobs)
      assertThatThrownBy { stream.open(jobs) }.isInstanceOf(IllegalStateException::class.java)
      stream.close()
      stream.close()
      stream.unsubscribe("a")
      assertThatThrownBy { stream.open(jobs) }.isInstanceOf(IllegalStateException::class.java)
      assertThatThrownBy { stream.subscribe("a", lock, 1) }.isInstanceOf(IllegalStateException::class.java)
    }
  }

  /** Reads no variables before it is told to go on. */
  private class SlowConverter(private val converter: VariablesConverter = JacksonVariablesConverter()) : VariablesConverter by converter {
    val begun = CountDownLatch(1)
    val goOn = CountDownLatch(1)

    override fun fromJson(json: String): Map<String, Any?> {
      begun.countDown()
      goOn.await()
      return converter.fromJson(json)
    }
  }

  private fun stream(
    engine: LocalJobStreamEngine, headers: Map<String, String> = emptyMap(), variables: VariablesConverter = JacksonVariablesConverter(),
  ) = ZenBpmJobStream(ZenBpmClientConfiguration("http://localhost:1", engine.address, "client", headers = headers), variables)
}
