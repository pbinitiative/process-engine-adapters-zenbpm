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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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
class TcpRelay private constructor(@Volatile private var target: InetSocketAddress) : AutoCloseable {

  // daemons, so that a relay a test forgot to close does not keep the JVM alive
  private val threads: ExecutorService = Executors.newCachedThreadPool { task -> Thread(task, "tcp-relay").apply { isDaemon = true } }

  private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

  @Volatile
  private var listener: ServerSocket = listen(0)

  private val port: Int = listener.localPort

  @Volatile
  private var accepting: Future<*> = accept(listener)

  @Volatile
  private var swallowing = false

  /** Where the client connects to, as `host:port`. */
  val address: String = "localhost:$port"

  /**
   * Breaks every connection and refuses new ones, like a network that went away. When it returns, the port is free, and
   * [restoreTo] may follow at once.
   */
  fun cut() {
    closeQuietly(listener)
    untilNobodyAcceptsAnyMore()
    sockets.forEach(::closeQuietly)
    sockets.clear()
  }

  /** Takes connections again on the same port, after a [cut], and relays them to [address], given as `host:port`. */
  fun restoreTo(address: String) {
    target = socketAddress(address)
    listener = listen(port)
    accepting = accept(listener)
  }

  /**
   * Passes nothing on while [swallow] is `true`, and closes nothing either, like a path a NAT or a load balancer dropped
   * silently. What was sent meanwhile is lost, and a connection opened meanwhile never reaches the engine.
   */
  fun swallow(swallow: Boolean) {
    swallowing = swallow
  }

  /** Breaks every connection for good. */
  override fun close() {
    cut()
    threads.shutdownNow()
  }

  // Closing a server socket returns before its port is free: the thread that waits in accept() holds the socket until it has
  // woken up, and until then a new socket cannot listen on the port ("Address already in use"). That thread is also the only
  // one that adds connections, so once it is gone every connection is known and none is left out of the cut.
  private fun untilNobodyAcceptsAnyMore() {
    try {
      accepting.get(10, TimeUnit.SECONDS)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw IllegalStateException("Interrupted while the relay on port $port was cut.", e)
    } catch (e: ExecutionException) {
      throw IllegalStateException("The relay on port $port did not stop accepting connections.", e)
    } catch (e: TimeoutException) {
      throw IllegalStateException("The relay on port $port did not stop accepting connections.", e)
    }
  }

  private fun accept(server: ServerSocket): Future<*> = threads.submit {
    while (!server.isClosed) {
      val client = try {
        server.accept()
      } catch (e: IOException) {
        // the relay was cut
        continue
      }
      sockets.add(client)
      if (!swallowing) {
        connectToTarget(client)
      }
    }
  }

  private fun connectToTarget(client: Socket) {
    val engine = try {
      Socket(target.hostString, target.port)
    } catch (e: IOException) {
      // the engine is not there, which the client learns from a closed connection
      close(client)
      return
    }
    sockets.add(engine)
    threads.execute { pump(client, engine) }
    threads.execute { pump(engine, client) }
  }

  private fun pump(from: Socket, to: Socket) {
    val buffer = ByteArray(8192)
    try {
      val input = from.getInputStream()
      val output = to.getOutputStream()
      while (true) {
        val read = input.read(buffer)
        if (read < 0) {
          break
        }
        if (!swallowing) {
          output.write(buffer, 0, read)
          output.flush()
        }
      }
    } catch (e: IOException) {
      // one side went away
    } finally {
      close(from)
      close(to)
    }
  }

  private fun close(socket: Socket) {
    closeQuietly(socket)
    sockets.remove(socket)
  }

  companion object {

    /** A relay to [address], given as `host:port`, on a port the operating system picks. */
    @JvmStatic
    fun to(address: String): TcpRelay = TcpRelay(socketAddress(address))

    private fun listen(port: Int): ServerSocket = ServerSocket().apply {
      reuseAddress = true
      bind(InetSocketAddress(InetAddress.getLoopbackAddress(), port))
    }

    private fun socketAddress(address: String): InetSocketAddress =
      InetSocketAddress.createUnresolved(address.substringBeforeLast(':'), address.substringAfterLast(':').toInt())

    private fun closeQuietly(closeable: AutoCloseable) {
      try {
        closeable.close()
      } catch (e: Exception) {
        // closed already
      }
    }
  }
}
