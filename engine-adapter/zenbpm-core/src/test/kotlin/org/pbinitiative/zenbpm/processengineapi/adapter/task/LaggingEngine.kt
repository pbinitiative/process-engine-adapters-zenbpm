/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import com.sun.net.httpserver.HttpServer
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.util.concurrent.Executors

/**
 * A local HTTP server in front of the shared engine, which passes everything on and can answer a request as a node would that lags behind, or as a list does whose
 * pages shifted. The one node of the tests never does either.
 */
internal class LaggingEngine : AutoCloseable {

  class Answer(val status: Int, val body: String)

  /** Changes the answer the engine gave to a request, named by its method and its path without the query. */
  @Volatile
  var change: (request: String, Answer) -> Answer = { _, answer -> answer }

  private val engine = ZenBpmEngineContainer.shared().restAddress
  private val threads = Executors.newVirtualThreadPerTaskExecutor()
  private val http = HttpClient.newHttpClient()
  private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
    executor = threads
    createContext("/") { exchange ->
      exchange.use {
        val body = it.requestBody.readAllBytes()
        val request = HttpRequest.newBuilder(URI("$engine${it.requestURI}")).method(it.requestMethod, BodyPublishers.ofByteArray(body))
        it.requestHeaders["Content-Type"]?.forEach { type -> request.header("Content-Type", type) }
        val answer = http.send(request.build(), BodyHandlers.ofString()).let { answer -> Answer(answer.statusCode(), answer.body()) }
        val changed = change("${it.requestMethod} ${it.requestURI.path}", answer)
        it.responseHeaders.add("Content-Type", "application/json")
        val bytes = changed.body.encodeToByteArray()
        it.sendResponseHeaders(changed.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        it.responseBody.write(bytes)
      }
    }
    start()
  }

  val address = "http://${server.address.address.hostAddress}:${server.address.port}"

  override fun close() {
    server.stop(0)
    threads.shutdownNow()
    http.close()
  }
}
