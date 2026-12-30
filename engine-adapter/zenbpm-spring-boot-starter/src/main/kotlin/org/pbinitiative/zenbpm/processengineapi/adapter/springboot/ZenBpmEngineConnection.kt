/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

/**
 * The commands of the adapter with the threads they run on, one virtual thread for each, see decision 39 in the repository's DECISIONS.md.
 *
 * The executor is in here and no bean: Spring Boot would take one for the executor of the application, and leave out its own.
 *
 * It ends with the application context and not with the process application lifecycle, which stops before the web server does: requests that are still served then may send
 * commands. Spring ends whatever uses this first, and the [client] after it.
 */
class ZenBpmEngineConnection internal constructor(client: ZenBpmRestClient, retryTime: Duration, private val patience: Duration) : AutoCloseable {

  constructor(client: ZenBpmRestClient, retryTime: Duration) : this(client, retryTime, Duration.ofSeconds(5))

  private val executor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()

  val commands: EngineCommands = EngineCommands(client, ZenBpmCommandRetry(retryTime), executor)

  /**
   * Takes no further command, waits a short time for the answers to those under way, and interrupts the rest: a command that is repeated because the engine is away, or a
   * correlation that waits for its process, may go on for much longer.
   */
  override fun close() {
    executor.shutdown()
    if (finishedWithin(patience)) return
    logger.warn { "PROCESS-ENGINE-ZENBPM-401: Commands to the engine are still under way $patience after the application began to end, and are given up. Whether the engine carried them out is not known." }
    executor.shutdownNow()
    // Their futures fail before the client goes away under them.
    finishedWithin(LAST_MOMENT)
  }

  private fun finishedWithin(time: Duration): Boolean = try {
    executor.awaitTermination(time.toNanos(), TimeUnit.NANOSECONDS)
  } catch (e: InterruptedException) {
    Thread.currentThread().interrupt()
    executor.isTerminated
  }

  private companion object {
    val LAST_MOMENT: Duration = Duration.ofSeconds(1)
  }
}
