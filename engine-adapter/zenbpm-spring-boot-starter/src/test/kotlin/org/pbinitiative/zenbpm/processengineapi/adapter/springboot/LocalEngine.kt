/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Answers as the test wants, for what the starter does with a command and what it puts into one. Nothing here is a claim about the engine.
 *
 * @param held whether every request waits for [answerIn]
 */
internal class LocalEngine(private val status: Int = 200, private val body: String = "{}", held: Boolean = false) : AutoCloseable {

  /** What was asked, as path and body. */
  val requests: MutableList<Pair<String, String>> = CopyOnWriteArrayList()

  private val asked = CountDownLatch(1)
  private val answer = CountDownLatch(if (held) 1 else 0)
  private val threads = Executors.newVirtualThreadPerTaskExecutor()
  private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
    executor = threads
    createContext("/") { exchange ->
      requests += exchange.requestURI.path to exchange.requestBody.readAllBytes().decodeToString()
      asked.countDown()
      answer.await()
      val body = body.toByteArray()
      exchange.responseHeaders.add("Content-Type", "application/json")
      exchange.sendResponseHeaders(status, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    start()
  }

  val address = "http://localhost:${server.address.port}"

  fun awaitRequest() = check(asked.await(30, TimeUnit.SECONDS)) { "Nothing was asked." }

  fun answerIn(time: Duration) {
    thread(isDaemon = true) {
      Thread.sleep(time)
      answer.countDown()
    }
  }

  override fun close() {
    answer.countDown()
    server.stop(0)
    threads.shutdownNow()
  }
}
