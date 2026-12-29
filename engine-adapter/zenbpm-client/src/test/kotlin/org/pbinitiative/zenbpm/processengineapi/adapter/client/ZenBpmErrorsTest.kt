/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.sun.net.httpserver.HttpExchange
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalEngine.Companion.NO_ANSWER
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalEngine.Companion.answering
import org.pbinitiative.zenbpm.processengineapi.adapter.client.LocalEngine.Companion.brokenOff
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.reflect.KClass

/**
 * How every call of the client fails, and how often it was sent, against a server that counts. What the engine really answers is in
 * [ZenBpmErrorsIT]. Every call goes through a [ZenBpmCommandRetry] that would repeat it at least once.
 */
internal class ZenBpmErrorsTest {

  private val clock = ClockOfPauses()
  private val retry = ZenBpmCommandRetry(Duration.ofMillis(100), clock, clock::pass)
  private val calls = ClientCalls.all
  private val harmful = calls.filter { !it.harmless }
  private val harmless = calls.filter { it.harmless }

  @Test
  fun `a start, a publication and a failure without its delivery are sent once when the answer is lost`() {
    assertThat(harmful.map { it.method })
      .containsExactlyInAnyOrder("startInstance(String)", "startInstance(long)", "startInstanceAt(long)", "publishMessage(String)", "failJob(long)")

    harmful.forEach { assertEnds(it, NO_ANSWER, ZenBpmException.OutcomeUnknown::class, sent = 1) }
  }

  @Test
  fun `every other call is sent again when the answer is lost`() {
    harmless.forEach { assertEnds(it, NO_ANSWER, ZenBpmException.Unavailable::class, sent = 2) }
  }

  @Test
  fun `without a repetition of ours every call but a GET is sent once, whatever the HTTP client of the JDK thinks of it`() {
    calls.filter { !it.request.startsWith("GET") }.forEach { call ->
      LocalEngine(NO_ANSWER).use { engine ->
        engine.withClient { client -> runCatching { call.send(client) } }
        assertThat(engine.requests).describedAs("%s", call).hasSize(1)
      }
    }
    LocalEngine(NO_ANSWER).use { engine ->
      engine.withClient { client -> runCatching { client.status() } }
      println("The HTTP client of the JDK sent a GET without an answer ${engine.requests.size} times.")
    }
  }

  @ParameterizedTest
  @ValueSource(ints = [502, 503, 504])
  fun `a node that was not reached may have carried the command out all the same`(status: Int) {
    harmful.forEach { assertEnds(it, answering(status), ZenBpmException.OutcomeUnknown::class, sent = 1, status = status) }
    // For the readiness 503 is an answer.
    harmless.filter { it.method != "ready()" || status != 503 }
      .forEach { assertEnds(it, answering(status), ZenBpmException.Unavailable::class, sent = 2, status = status) }
  }

  @ParameterizedTest
  @ValueSource(ints = [302, 400, 401, 403, 405, 408, 413, 415, 429, 500, 501])
  fun `every other status is a refusal, and the call is sent once`(status: Int) {
    calls.forEach { assertEnds(it, answering(status, headers = mapOf("Location" to "/elsewhere")), ZenBpmException.Permanent::class, sent = 1, status = status) }
  }

  @Test
  fun `404 means something else for each call`() {
    val answers = setOf("processDefinition(long)", "instance(long)", "deleteVariable(long)", "job(long)")
    val gone = setOf("completeJob(long)", "failJob(long)", "extendLock(long)", "assignJob(long)")

    calls.forEach { call ->
      when (call.method) {
        in answers -> assertThat(outcome(call, answering(404)).getOrThrow()).isIn(null, false)
        in gone -> assertEnds(call, answering(404), ZenBpmException.Gone::class, sent = 1, status = 404)
        "publishMessage(String)" -> assertEnds(call, answering(404), ZenBpmException.NotWaiting::class, sent = 1, status = 404)
        else -> assertEnds(call, answering(404), ZenBpmException.Permanent::class, sent = 1, status = 404)
      }
    }
  }

  @Test
  fun `409 says of a job that it is gone, of a lock that it is lost, and is a refusal otherwise`() {
    calls.forEach { call ->
      val expected = when (call.method) {
        "completeJob(long)", "failJob(long)" -> ZenBpmException.Gone::class
        "extendLock(long)" -> ZenBpmException.LockLost::class
        else -> ZenBpmException.Permanent::class
      }
      assertEnds(call, answering(409), expected, sent = 1, status = 409)
    }
  }

  @Test
  fun `an answer that broke off is no answer, except for a call that needs only its status`() {
    val needsOnlyTheStatus = setOf("setVariables(long)", "deleteVariable(long)", "completeJob(long)", "failJob(long)", "assignJob(long)", "ready()")
    calls.forEach { call ->
      when {
        call.method in needsOnlyTheStatus -> assertThat(outcome(call, brokenOff(200)).isSuccess).describedAs("%s", call).isTrue()
        call.harmless -> assertEnds(call, brokenOff(200), ZenBpmException.Unavailable::class, sent = 2, status = 200)
        else -> assertEnds(call, brokenOff(200), ZenBpmException.OutcomeUnknown::class, sent = 1, status = 200)
      }
    }
  }

  @Test
  fun `an answer that is not what the contract promises is not asked for again`() {
    calls.filter { it.method !in setOf("setVariables(long)", "deleteVariable(long)", "completeJob(long)", "failJob(long)", "assignJob(long)", "ready()") }
      .forEach { call ->
        val expected = if (call.harmless) ZenBpmException.Permanent::class else ZenBpmException.OutcomeUnknown::class
        assertEnds(call, answering(200, "[]"), expected, sent = 1, status = 200)
      }
  }

  @Test
  fun `a refusal whose text broke off is still a refusal`() {
    calls.forEach { assertEnds(it, brokenOff(500), ZenBpmException.Permanent::class, sent = 1, status = 500) }
  }

  @Test
  fun `a connection that is refused has sent nothing, so any call may be repeated`() {
    val nobody = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { "http://127.0.0.1:${it.localPort}" }
    client(nobody).use { client ->
      calls.forEach { call ->
        var attempts = 0
        val failure = runCatching { retry.call { attempts++; call.send(client) } }.exceptionOrNull()

        assertThat(failure).describedAs("%s", call).isInstanceOf(ZenBpmException.Unavailable::class.java)
        assertThat(attempts).isGreaterThan(1)
      }
    }
  }

  @Test
  fun `a connection that does not come about in time has sent nothing either`() {
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      // Nobody accepts, so the queue of the server fills up, and Linux lets further connections wait.
      val waiting = List(3) { Socket().apply { runCatching { connect(server.localSocketAddress, 100) } } }
      try {
        client("http://127.0.0.1:${server.localPort}", Duration.ofSeconds(1)).use { client ->
          val failure = runCatching { client.startInstance("p") }.exceptionOrNull()

          assertThat(failure).isInstanceOf(ZenBpmException.Unavailable::class.java)
        }
      } finally {
        waiting.forEach { it.close() }
      }
    }
  }

  @Test
  fun `a call that takes too long ends, whether the headers are late or the body`() {
    val headersLate = { end: CountDownLatch -> { _: HttpExchange -> end.await() } }
    val bodyLate = { end: CountDownLatch ->
      { exchange: HttpExchange ->
        exchange.sendResponseHeaders(200, 1000)
        exchange.responseBody.flush()
        end.await()
      }
    }
    listOf(headersLate, bodyLate).forEach { late ->
      val end = CountDownLatch(1)
      val begin = System.nanoTime()
      LocalEngine(late(end)).use { engine ->
        client(engine.address, Duration.ofMillis(300)).use { client ->
          assertThat(runCatching { client.status() }.exceptionOrNull()).isInstanceOf(ZenBpmException.Unavailable::class.java).hasMessageContaining("PT0.3S")
          assertThat(runCatching { client.startInstance("p") }.exceptionOrNull()).isInstanceOf(ZenBpmException.OutcomeUnknown::class.java)
          assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(10))
        }
        end.countDown()
      }
    }
  }

  @Test
  fun `an interrupt ends the call and stays with the thread`() {
    val arrived = CountDownLatch(1)
    LocalEngine { arrived.countDown(); Thread.sleep(60_000) }.use { engine ->
      client(engine.address, Duration.ofSeconds(30)).use { client ->
        var failure: Throwable? = null
        var stillInterrupted = false
        val caller = thread {
          failure = runCatching { client.startInstance("p") }.exceptionOrNull()
          stillInterrupted = Thread.interrupted()
        }
        arrived.await()

        caller.interrupt()
        caller.join(10_000)

        assertThat(failure).isInstanceOf(ZenBpmException.OutcomeUnknown::class.java)
        assertThat(stillInterrupted).isTrue()
      }
    }
  }

  @Test
  fun `an exception names the call and quotes the engine, and holds nothing of the application`() {
    val secrets = mapOf("Authorization" to "secret-token")
    LocalEngine(answering(500, """{"code":"INTERNAL","message":"no such\n element","variables":"secret"}""")).use { engine ->
      val failure = engine.withClient(secrets) { client -> runCatching { client.startInstance("p", mapOf("a" to "secret"), "secret") }.exceptionOrNull() }

      assertThat(failure).hasMessage("POST /v1/process-instances: was answered with 500 INTERNAL: no such element")
    }
    LocalEngine(answering(502, "<html>secret</html>")).use { engine ->
      val failure = engine.withClient(secrets) { client -> runCatching { client.startInstance("p", mapOf("a" to "secret"), "secret") }.exceptionOrNull() }

      assertThat(failure.toString()).contains("POST /v1/process-instances", "502").doesNotContain("secret")
    }
  }

  @Test
  fun `an exception does not repeat the value of a header a proxy quotes`() {
    val headers = mapOf("Authorization" to "Bearer secret-token", "X-Key" to "other-secret", "X-Tenant" to "a")
    val answer = """{"code":"other-secret","message":"a token 'secret-token' of 'Bearer secret-token' is not known"}"""
    LocalEngine(answering(401, answer)).use { engine ->
      val failure = engine.withClient(headers) { client -> runCatching { client.status() }.exceptionOrNull() }

      assertThat(failure).hasMessage("GET /system/status: was answered with 401 ***: a token '***' of '***' is not known")
    }
  }

  @Test
  fun `closing the client ends the calls that wait for an answer, and does not wait for them`() {
    val arrived = CountDownLatch(2)
    LocalEngine { arrived.countDown(); Thread.sleep(60_000) }.use { engine ->
      val client = client(engine.address, Duration.ofSeconds(30))
      val failures = CopyOnWriteArrayList<Throwable?>()
      val callers = listOf<() -> Unit>({ client.startInstance("p") }, { client.completeJob(1) })
        .map { call -> thread { failures += runCatching(call).exceptionOrNull() } }
      arrived.await()
      val begin = System.nanoTime()

      client.close()
      callers.forEach { it.join(20_000) }

      assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(10))
      assertThat(failures.map { it?.javaClass?.simpleName }).containsExactlyInAnyOrder("OutcomeUnknown", "Unavailable")
      assertThat(failures).allSatisfy { assertThat(it).hasMessageContaining("the client was closed") }
    }
  }

  private fun assertEnds(
    call: ClientCall, answer: (HttpExchange) -> Unit, expected: KClass<out ZenBpmException>, sent: Int, status: Int? = null,
  ) {
    var requests = 0
    val failure = outcome(call, answer) { requests = it }.exceptionOrNull()

    assertThat(failure).describedAs("%s", call).isInstanceOf(expected.java)
    assertThat((failure as ZenBpmException).status).describedAs("%s", call).isEqualTo(status)
    if (sent == 1) assertThat(requests).describedAs("%s", call).isEqualTo(1) else assertThat(requests).describedAs("%s", call).isGreaterThanOrEqualTo(sent)
  }

  private fun outcome(call: ClientCall, answer: (HttpExchange) -> Unit, requests: (Int) -> Unit = {}): Result<Any?> =
    LocalEngine(answer).use { engine ->
      engine.withClient { client -> runCatching { retry.call { call.send(client) } } }.also { requests(engine.requests.size) }
    }

  private fun client(address: String, timeout: Duration = Duration.ofSeconds(10)) =
    ZenBpmRestClient(ZenBpmClientConfiguration(address, "localhost:1", "client", requestTimeout = timeout))
}
