/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * An HTTP server for what no engine can be made to do: to break off an answer, or to count the requests that reached it. What an engine
 * answers is tested with an engine.
 */
internal class LocalEngine(private val answer: (HttpExchange) -> Unit) : AutoCloseable {

  class Request(val method: String, val path: String, val query: String?, val headers: Map<String, List<String>>, val body: String)

  val requests: MutableList<Request> = CopyOnWriteArrayList()

  private val threads = Executors.newCachedThreadPool()
  private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
    executor = threads
    createContext("/") { exchange ->
      val body = exchange.requestBody.readAllBytes().decodeToString()
      requests += Request(exchange.requestMethod, exchange.requestURI.rawPath, exchange.requestURI.rawQuery, exchange.requestHeaders.toMap(), body)
      exchange.use(answer)
    }
    start()
  }

  val address = "http://${server.address.address.hostAddress}:${server.address.port}"

  override fun close() {
    server.stop(0)
    threads.shutdownNow()
  }

  companion object {

    /** Takes the request and closes the connection without a word. */
    val NO_ANSWER: (HttpExchange) -> Unit = { }

    /** Promises more than it sends. */
    fun brokenOff(status: Int): (HttpExchange) -> Unit = {
      it.sendResponseHeaders(status, 1000)
      it.responseBody.write("""{"key":1""".encodeToByteArray())
      it.responseBody.flush()
    }

    fun answering(status: Int, body: String = "", headers: Map<String, String> = emptyMap()): (HttpExchange) -> Unit = {
      headers.forEach { (name, value) -> it.responseHeaders.add(name, value) }
      it.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.encodeToByteArray().size.toLong())
      if (body.isNotEmpty()) it.responseBody.write(body.encodeToByteArray())
    }
  }
}

internal fun <R> LocalEngine.withClient(headers: Map<String, String> = emptyMap(), block: (ZenBpmRestClient) -> R): R =
  ZenBpmRestClient(ZenBpmClientConfiguration(address, "localhost:1", "client", headers = headers)).use(block)
