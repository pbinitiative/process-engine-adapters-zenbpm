/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal class TcpRelayTest {

  /**
   * A test restores a relay right after it cut it, so the cut has to leave the port free. Closing the listening socket returns
   * while the thread that accepts still holds it, and on a busy machine that thread wakes up late enough for the next listener
   * to find the address in use.
   */
  @Test
  fun `a relay that was cut is restored on its port at once, also while every processor is busy`() {
    val busy = AtomicBoolean(true)
    // twice as many threads as processors, so that the relay's thread has to wait for its turn
    repeat(2 * Runtime.getRuntime().availableProcessors()) {
      thread(isDaemon = true) {
        while (busy.get()) {
          Thread.onSpinWait()
        }
      }
    }
    try {
      server().use { engine ->
        TcpRelay.to(addressOf(engine)).use { relay ->
          // enough for a relay without the wait to fail on every machine it was tried on
          repeat(2_000) {
            relay.cut()
            relay.restoreTo(addressOf(engine))
          }

          connect(relay).use { client -> assertRelayed(client, engine) }
        }
      }
    } finally {
      busy.set(false)
    }
  }

  @Test
  fun `a cut breaks the open connections and refuses new ones`() {
    server().use { engine ->
      TcpRelay.to(addressOf(engine)).use { relay ->
        connect(relay).use { client ->
          assertRelayed(client, engine)

          relay.cut()

          assertThat(client.isAtItsEnd()).isTrue()
          assertThatThrownBy { connect(relay) }.isInstanceOf(IOException::class.java)
        }
      }
    }
  }

  @Test
  fun `a relay is restored to another engine`() {
    server().use { first ->
      server().use { second ->
        TcpRelay.to(addressOf(first)).use { relay ->
          relay.cut()
          relay.restoreTo(addressOf(second))

          connect(relay).use { client -> assertRelayed(client, second) }
        }
      }
    }
  }

  @Test
  fun `a relay that swallows passes nothing on and keeps the connection open`() {
    server().use { engine ->
      TcpRelay.to(addressOf(engine)).use { relay ->
        connect(relay).use { client ->
          val arrived = assertRelayed(client, engine)
          arrived.soTimeout = 300

          relay.swallow(true)
          client.getOutputStream().write(1)
          assertThatThrownBy { arrived.getInputStream().read() }.isInstanceOf(SocketTimeoutException::class.java)

          relay.swallow(false)
          arrived.soTimeout = LIMIT
          client.getOutputStream().write(2)
          assertThat(arrived.getInputStream().read()).isEqualTo(2)
        }
      }
    }
  }

  @Test
  fun `a relay that swallows the answers passes on what the client sends`() {
    server().use { engine ->
      TcpRelay.to(addressOf(engine)).use { relay ->
        relay.swallowAnswers(true)
        connect(relay).use { client ->
          val arrived = assertRelayed(client, engine)
          client.soTimeout = 300

          arrived.getOutputStream().write(1)
          assertThatThrownBy { client.getInputStream().read() }.isInstanceOf(SocketTimeoutException::class.java)

          relay.swallowAnswers(false)
          client.soTimeout = LIMIT
          arrived.getOutputStream().write(2)
          assertThat(client.getInputStream().read()).isEqualTo(2)
        }
      }
    }
  }

  @Test
  fun `a client learns from a closed connection that the engine is not there`() {
    val address = server().use { addressOf(it) }
    TcpRelay.to(address).use { relay ->
      connect(relay).use { client -> assertThat(client.isAtItsEnd()).isTrue() }
    }
  }

  @Test
  fun `a connection opened while the relay swallows is let go when the client closes it`() {
    server().use { engine ->
      TcpRelay.to(addressOf(engine)).use { relay ->
        relay.swallow(true)
        connect(relay).use { client ->
          client.getOutputStream().write(1)
          // the client's half only, so that it can still see what the relay does with the other one
          client.shutdownOutput()

          assertThat(client.isAtItsEnd()).isTrue()
        }
      }
    }
  }

  /** An engine that is paused, or too busy to accept, neither takes a connection nor refuses it. */
  @Test
  fun `a cut does not wait for a connection the engine leaves unanswered`() {
    server(backlog = 1).use { engine ->
      TcpRelay.to(addressOf(engine)).use { relay ->
        connect(relay).use { client ->
          assertRelayed(client, engine)
          val waiting = fillTheBacklogOf(engine)
          connect(relay).use { unanswered ->
            assertTimeoutPreemptively(Duration.ofSeconds(5)) { relay.cut() }

            assertThat(client.isAtItsEnd()).isTrue()
            assertThat(unanswered.isAtItsEnd()).isTrue()
          }

          // Once the engine takes connections again, that attempt must not arrive after all. TCP repeats it after a second.
          waiting.forEach { _ -> engine.accept().close() }
          engine.soTimeout = 2_500
          assertThatThrownBy { engine.accept() }.isInstanceOf(SocketTimeoutException::class.java)
          waiting.forEach(Socket::close)
        }
      }
    }
  }

  // Until the operating system leaves the next connection without an answer.
  private fun fillTheBacklogOf(engine: ServerSocket): List<Socket> = buildList {
    repeat(20) {
      val socket = Socket()
      try {
        socket.connect(engine.localSocketAddress, 500)
        add(socket)
      } catch (e: SocketTimeoutException) {
        socket.close()
        return@buildList
      }
    }
    error("The operating system answers more connections than the backlog holds.")
  }

  // Every blocking call has a limit: an interrupt does not end one, so JUnit could not stop a test that hangs in it.
  private fun server(backlog: Int = 50) = ServerSocket(0, backlog, InetAddress.getLoopbackAddress()).apply { soTimeout = LIMIT }

  private fun addressOf(server: ServerSocket) = "localhost:${server.localPort}"

  private fun connect(relay: TcpRelay) = Socket(InetAddress.getLoopbackAddress(), relay.address.substringAfter(':').toInt()).apply { soTimeout = LIMIT }

  private fun assertRelayed(client: Socket, engine: ServerSocket): Socket {
    val arrived = engine.accept().apply { soTimeout = LIMIT }
    client.getOutputStream().write(42)
    assertThat(arrived.getInputStream().read()).isEqualTo(42)
    return arrived
  }

  // the end of the stream or a reset, whichever the closing side sent
  private fun Socket.isAtItsEnd(): Boolean = try {
    getInputStream().read() == -1
  } catch (e: SocketTimeoutException) {
    false
  } catch (e: IOException) {
    true
  }

  private companion object {
    const val LIMIT = 10_000
  }
}
