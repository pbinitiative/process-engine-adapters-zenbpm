/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import kotlin.concurrent.thread

/**
 * Stands in for the network between a client and an engine in a test of what happens when that network, or the engine behind
 * it, goes away. The client connects to [address], which never changes. The test cuts the relay, and restores it to the same
 * engine or to the new address of a restarted one.
 *
 * ```
 * TcpRelay.to(engine.grpcAddress).use { relay ->
 *   val client = connectTo(relay.address)
 *   relay.cut()
 *   engine.restart()
 *   relay.restoreTo(engine.grpcAddress)
 * }
 * ```
 */
class TcpRelay private constructor(address: String) : AutoCloseable {

  @Volatile
  private var line = Line(listen(0), address)

  private val port: Int = line.listener.localPort

  @Volatile
  private var swallowing = false

  @Volatile
  private var swallowingAnswers = false

  /** Where the client connects to, as `host:port`. */
  val address: String = "localhost:$port"

  init {
    line.open()
  }

  /**
   * Breaks every connection and refuses new ones, like a network that went away. When it returns, the port is free, and
   * [restoreTo] may follow at once.
   */
  fun cut() = line.cut()

  /** Takes connections again on the same port, after a [cut], and relays them to [address], given as `host:port`. */
  fun restoreTo(address: String) {
    line = Line(listen(port), address).apply { open() }
  }

  /**
   * Passes nothing on while [swallow] is `true`, and does not say so to anybody, like a path a NAT or a load balancer dropped
   * silently. What was sent meanwhile is lost, and a connection opened meanwhile never reaches the engine. A connection one
   * side closes is closed on the other one as well.
   */
  fun swallow(swallow: Boolean) {
    swallowing = swallow
  }

  /** Passes on what the client sends, and nothing of what comes back, while [swallow] is `true`: the engine acts, and nobody hears of it. */
  fun swallowAnswers(swallow: Boolean) {
    swallowingAnswers = swallow
  }

  /** Breaks every connection for good. */
  override fun close() = cut()

  /**
   * What the relay does between two cuts: the socket it listens on, and the connections it took there. A thread that is still at
   * work after the cut finds its own line broken, and cannot add a connection to the next one.
   */
  private inner class Line(val listener: ServerSocket, private val target: String) {

    private val sockets = mutableSetOf<Socket>()
    private var broken = false
    private lateinit var accepting: Thread

    fun open() {
      accepting = start { acceptConnections() }
    }

    // Closing a server socket returns before its port is free: the thread that waits in accept() holds the socket until it has
    // woken up, and until then a new socket cannot listen on the port ("Address already in use").
    fun cut() {
      closeQuietly(listener)
      try {
        accepting.join(LIMIT.toMillis())
        check(!accepting.isAlive) { "The relay on port ${listener.localPort} did not stop accepting connections." }
      } finally {
        breakConnections()
      }
    }

    private fun breakConnections() = synchronized(sockets) {
      broken = true
      sockets.forEach(::closeQuietly)
      sockets.clear()
    }

    private fun acceptConnections() {
      while (!listener.isClosed) {
        val client = try {
          listener.accept()
        } catch (e: IOException) {
          // the relay was cut
          continue
        }
        // On a thread of its own, because an engine that does not answer holds whoever connects to it, and a cut waits for this one.
        if (add(client)) {
          start { if (swallowing) discard(client) else connectToTarget(client) }
        }
      }
    }

    private fun connectToTarget(client: Socket) {
      val engine = Socket()
      // Added before it connects, so that a cut ends the attempt.
      if (!add(engine)) {
        return
      }
      try {
        engine.connect(InetSocketAddress(target.substringBeforeLast(':'), target.substringAfterLast(':').toInt()))
      } catch (e: IOException) {
        // the engine is not there, which the client learns from a closed connection
        close(client)
        close(engine)
        return
      }
      start { pump(client, engine) { swallowing } }
      pump(engine, client) { swallowing || swallowingAnswers }
    }

    private fun pump(from: Socket, to: Socket, swallowed: () -> Boolean) = readUntilTheEnd(from, closeAlso = to) { bytes, count ->
      if (!swallowed()) {
        to.getOutputStream().write(bytes, 0, count)
      }
    }

    private fun discard(client: Socket) = readUntilTheEnd(client) { _, _ -> }

    private fun readUntilTheEnd(from: Socket, closeAlso: Socket? = null, handle: (ByteArray, Int) -> Unit) {
      val buffer = ByteArray(8192)
      try {
        val input = from.getInputStream()
        while (true) {
          val read = input.read(buffer)
          if (read < 0) {
            break
          }
          handle(buffer, read)
        }
      } catch (e: IOException) {
        // one side went away
      } finally {
        close(from)
        closeAlso?.let(::close)
      }
    }

    /** `false`, and [socket] closed, when the line was cut in the meantime. */
    private fun add(socket: Socket): Boolean = synchronized(sockets) {
      if (broken) closeQuietly(socket) else sockets.add(socket)
      !broken
    }

    private fun close(socket: Socket) {
      closeQuietly(socket)
      synchronized(sockets) { sockets.remove(socket) }
    }
  }

  companion object {

    private val LIMIT = Duration.ofSeconds(10)

    /** A relay to [address], given as `host:port`, on a port the operating system picks. */
    @JvmStatic
    fun to(address: String): TcpRelay = TcpRelay(address)

    private fun listen(port: Int): ServerSocket = ServerSocket().apply {
      reuseAddress = true
      bind(InetSocketAddress(InetAddress.getLoopbackAddress(), port))
    }

    // a daemon, so that a relay a test forgot to close does not keep the JVM alive
    private fun start(work: () -> Unit): Thread = thread(isDaemon = true, name = "tcp-relay", block = work)

    private fun closeQuietly(closeable: AutoCloseable) {
      try {
        closeable.close()
      } catch (e: Exception) {
        // closed already
      }
    }
  }
}
