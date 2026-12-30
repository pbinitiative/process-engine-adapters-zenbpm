/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

/**
 * The two calls to the engine that only a test makes: cancelling an instance, and moving the timers. They are here and not in the client, so that no application can make them by
 * mistake, see decision 33 in the repository's DECISIONS.md. Nothing is repeated.
 *
 * @param restAddress of the engine, without a path
 */
internal class TestEngineCalls(private val restAddress: String, private val advanceTimeout: Duration = Duration.ofMinutes(1)) : AutoCloseable {

  private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()

  /**
   * Cancels an instance that somebody started, together with its sub-processes and the processes it called.
   *
   * @return why it may still be active, or `null` when it is not. That it has ended or never was is as good as cancelled.
   */
  fun cancel(processInstanceKey: Long): String? {
    val answer = try {
      post("/v1/process-instances/$processInstanceKey/cancel", null, Duration.ofSeconds(10))
    } catch (e: IOException) {
      return "The engine did not answer: ${e.text()}"
    }
    return if (answer.statusCode() in CANCELLED) null else "The engine answered ${answer.quoted()}"
  }

  /**
   * Makes every timer that waits on the engine due earlier by [duration], which is rounded up to whole seconds, since the engine takes no fraction. Returns when the timers that are due
   * then have fired, and the engine has done the work that follows.
   *
   * @throws IllegalStateException when the engine does not do it. The text says whether timers may have moved all the same.
   */
  fun advanceTimers(duration: Duration) {
    val seconds = Math.addExact(duration.seconds, if (duration.nano > 0) 1 else 0)
    val answer = try {
      post("/system/v1/timers/advance", """{"duration":"PT${seconds}S"}""", advanceTimeout)
    } catch (e: ConnectException) {
      throw IllegalStateException("The timers were not moved, because the engine at $restAddress could not be reached: ${e.text()}", e)
    } catch (e: IOException) {
      throw IllegalStateException("The engine at $restAddress did not say whether it moved its timers, so they may have moved: ${e.text()}. The call is not repeated, because it would move them twice.", e)
    }
    when {
      answer.statusCode() == 200 -> return
      answer.statusCode() == 403 -> error(
        "The engine at $restAddress does not let anyone move its timers. Only one that is started with CLUSTER_ENGINE_TEST_MODE=true does, and that is for tests alone. It answered ${answer.quoted()}"
      )
      "ADVANCE_INCOMPLETE" in answer.body() -> error("The engine at $restAddress moved some of its timers and not all of them. It answered ${answer.quoted()}")
      else -> error("The engine at $restAddress did not move its timers. It answered ${answer.quoted()}")
    }
  }

  private fun post(path: String, json: String?, timeout: Duration): HttpResponse<String> {
    val request = HttpRequest.newBuilder(URI.create(restAddress + path)).timeout(timeout)
      .header("Content-Type", "application/json")
      .POST(json?.let(BodyPublishers::ofString) ?: BodyPublishers.noBody())
    return try {
      http.send(request.build(), BodyHandlers.ofString())
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw IOException("the thread was interrupted", e)
    }
  }

  private fun HttpResponse<String>.quoted() = "${statusCode()}: ${body().take(500).trim().ifEmpty { "(no text)" }}"

  private fun IOException.text() = message ?: javaClass.simpleName

  override fun close() = http.shutdownNow()

  private companion object {
    /** Cancelled, unknown, and ended before. */
    val CANCELLED = setOf(204, 404, 409)
  }
}
