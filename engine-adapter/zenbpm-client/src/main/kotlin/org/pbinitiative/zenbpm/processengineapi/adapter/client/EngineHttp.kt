/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import java.net.ConnectException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandler
import java.net.http.HttpResponse.BodyHandlers
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * One call of the REST API.
 *
 * @property path with its variable parts encoded by [segment]
 * @property query parameters by name; one that is `null` is left out
 * @property expected the statuses the caller reads itself. Every other one is an exception.
 */
internal class EngineCall(
  val method: String,
  val path: String,
  val repetition: Repetition,
  private val query: Map<String, Any?> = emptyMap(),
  val expected: Set<Int> = setOf(200, 201, 204),
) {

  /** Path and query, as they follow the address of the engine. */
  val target: String = path + query.entries.filter { it.value != null }
    .joinToString("&") { (name, value) -> "$name=${encoded(value.toString())}" }
    .let { if (it.isEmpty()) "" else "?$it" }

  override fun toString() = "$method $path"
}

/** An answer whose status was expected. [body] is `null` when it broke off, which only matters to a caller who needs it. */
internal class EngineAnswer(val call: EngineCall, val status: Int, val body: String?, private val brokenOff: String?, private val cause: Throwable?) {

  fun requireBody(): String = body ?: throw ZenBpmErrors.unanswered(call, status, "was answered with $status, but the answer broke off: $brokenOff", cause)
}

/**
 * Value of a path parameter. `URLEncoder` writes forms, where a space is a `+`; in a path that would be a plus sign.
 *
 * The engine decodes a parameter twice, except when the path holds an escape that need not be one: `a%2Fb` would become `a/b`, another
 * variable. So a value with a percent sign is escaped to its last character.
 */
internal fun segment(value: String): String =
  if ('%' in value) value.encodeToByteArray().joinToString("") { "%%%02x".format(it) } else encoded(value).replace("+", "%20")

private fun encoded(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

/** Sends calls to the engine and turns every way they can fail into a [ZenBpmException]. */
internal class EngineHttp(private val configuration: ZenBpmClientConfiguration, private val json: EngineJson) : AutoCloseable {

  private val timeout = configuration.requestTimeout
  private val http = HttpClient.newBuilder()
    .version(HttpClient.Version.HTTP_1_1)
    .followRedirects(HttpClient.Redirect.NEVER)
    // Shorter than the call may take: only what fails to connect is known not to have been sent.
    .connectTimeout(timeout.dividedBy(2))
    .build()

  @Volatile
  private var closed = false
  private val inFlight: MutableSet<CompletableFuture<*>> = ConcurrentHashMap.newKeySet()

  fun send(call: EngineCall, contentType: String? = null, body: ByteArray? = null): EngineAnswer {
    check(!closed) { "$call was called after the client was closed." }
    val request = HttpRequest.newBuilder(URI.create(configuration.restAddress + call.target))
      .timeout(timeout)
      .header("Accept", "application/json")
      .method(call.method, body?.let(BodyPublishers::ofByteArray) ?: BodyPublishers.noBody())
    contentType?.let { request.header("Content-Type", it) }
    configuration.headers.forEach { (name, value) -> request.setHeader(name, value) }

    val answer = exchange(call, request.build())
    if (answer.status !in call.expected) {
      throw ZenBpmErrors.answered(call, answer.status, "was answered with ${answer.status}${answer.reason()}")
    }
    return answer
  }

  private fun exchange(call: EngineCall, request: HttpRequest): EngineAnswer {
    // Kept when the headers arrive, so that the status survives a body that does not.
    val status = AtomicInteger()
    val keepingTheStatus = BodyHandler { info ->
      status.set(info.statusCode())
      BodyHandlers.ofString().apply(info)
    }
    val future = http.sendAsync(request, keepingTheStatus)
    inFlight += future
    // close() may have looked for calls just before.
    if (closed) future.cancel(true)

    fun failed(reason: String, cause: Throwable): EngineAnswer =
      if (status.get() != 0) EngineAnswer(call, status.get(), null, reason, cause)
      else throw ZenBpmErrors.unanswered(call, null, "got no answer: $reason", cause)

    return try {
      // The timeout of the request ends with the headers of the answer, and this one bounds its body as well.
      val response = future.get(timeout.plus(BODY_MARGIN).toMillis(), TimeUnit.MILLISECONDS)
      EngineAnswer(call, response.statusCode(), response.body(), null, null)
    } catch (e: ExecutionException) {
      when (val cause = e.cause ?: e) {
        is ConnectException, is HttpConnectTimeoutException -> throw ZenBpmErrors.notSent(call, "could not be sent: ${cause.text()}", cause)
        is HttpTimeoutException -> failed("nothing within $timeout", cause)
        // This is how the JDK's client reports what close() cancelled; the future itself would throw the exception as it is.
        is CancellationException -> failed("the client was closed", cause)
        else -> failed(cause.text(), cause)
      }
    } catch (e: TimeoutException) {
      future.cancel(true)
      failed("nothing within $timeout", e)
    } catch (e: InterruptedException) {
      future.cancel(true)
      Thread.currentThread().interrupt()
      failed("the calling thread was interrupted", e)
    } catch (e: CancellationException) {
      failed("the client was closed", e)
    } finally {
      inFlight -= future
    }
  }

  // The engine's own code and message only, for a proxy may answer with anything. The message has a line per cause.
  private fun EngineAnswer.reason(): String {
    val error = try {
      json.read(body.orEmpty(), ErrorAnswer::class.java)
    } catch (e: UnreadableAnswer) {
      return ""
    }
    // A proxy may quote the header it refused.
    val text = configuration.withoutSecrets(listOfNotNull(error.code, error.message).joinToString(": ", prefix = " "))
    return text.replace(Regex("\\s+"), " ").trimEnd()
  }

  private fun Throwable.text() = message?.let { "${javaClass.simpleName}: $it" } ?: javaClass.simpleName

  /**
   * Ends the calls that wait for an answer and the threads of the HTTP client, which cannot be asked for that before Java 21: there they
   * end when it is collected.
   */
  override fun close() {
    closed = true
    // The HTTP client waits for them when it is closed, up to the timeout of the request.
    inFlight.forEach { it.cancel(true) }
    (http as? AutoCloseable)?.close()
  }

  private companion object {
    val BODY_MARGIN: Duration = Duration.ofMillis(250)
  }
}
