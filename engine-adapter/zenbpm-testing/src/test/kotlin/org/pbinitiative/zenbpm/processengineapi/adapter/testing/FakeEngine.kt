/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** An HTTP server for what no engine can be made to do when a test wants it to. */
internal class FakeEngine(private val answer: (HttpExchange) -> Unit) : AutoCloseable {

  constructor(status: Int, body: String = "") : this({
    it.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.length.toLong())
    if (body.isNotEmpty()) it.responseBody.write(body.encodeToByteArray())
  })

  /** Path and body of each request. */
  val requests: MutableList<Pair<String, String>> = CopyOnWriteArrayList()

  private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
    createContext("/") { exchange ->
      requests += exchange.requestURI.path to exchange.requestBody.readAllBytes().decodeToString()
      exchange.use(answer)
    }
    start()
  }

  val address = "http://localhost:${server.address.port}"

  override fun close() = server.stop(0)
}
