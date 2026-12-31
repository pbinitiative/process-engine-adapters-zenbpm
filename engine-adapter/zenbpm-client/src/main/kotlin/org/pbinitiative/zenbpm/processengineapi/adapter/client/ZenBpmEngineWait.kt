/*
 * Copyright 2026 Phactum Softwareentwicklung GmbH
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, adapted there from vanillabp/camunda8-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.EngineStatus
import java.time.Duration
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

/**
 * Waits for an engine that starts together with the application, see decision 48 in the repository's DECISIONS.md. Without it the first call of the application would fail.
 *
 * @param address how the texts name the engine
 */
class ZenBpmEngineWait internal constructor(
  private val client: ZenBpmRestClient,
  private val address: String,
  private val askEvery: Duration,
  private val logEvery: Duration,
  private val testedCommit: String,
) {

  constructor(client: ZenBpmRestClient, address: String) : this(client, address, Duration.ofSeconds(2), Duration.ofSeconds(10), testedCommit())

  private val cancelled = CountDownLatch(1)

  /**
   * Waits until the engine reports that it takes work, and logs which engine that is.
   *
   * [time] limits when an attempt begins. The last one begins when it is over, and may take the request timeout. Zero asks once.
   *
   * @throws ZenBpmNotReadyException when the time is over, at once for an answer that no repetition changes, and when the thread is interrupted or the wait was [cancel]led
   */
  fun awaitReady(time: Duration) {
    logger.info { "PROCESS-ENGINE-ZENBPM-012: Waiting up to $time for the engine at $address to be ready." }
    val begun = System.nanoTime()
    var logged = begun
    var last: String? = null
    while (true) {
      requireWanted(last)
      val attempt = System.nanoTime()
      val answer = whyNotReady()
      // An engine that is ready changes nothing for an application that ends.
      requireWanted(answer ?: last)
      if (answer == null) {
        logEngine(since(begun))
        // That was a request as well, and may have taken its time.
        return requireWanted(last)
      }
      last = answer
      val waited = since(begun)
      if (waited >= time) throw ended("ended without success after $waited", answer)
      if (since(logged) >= logEvery) {
        logged = System.nanoTime()
        logger.info { "PROCESS-ENGINE-ZENBPM-013: Still waiting for the engine at $address, $waited of $time are over. The last answer was: $answer" }
      }
      pause(minOf(askEvery - since(attempt), time - waited), answer)
    }
  }

  /** Ends the wait, now or when it begins. For an application that is told to stop while it starts. The client may be closed right after it. */
  fun cancel() = cancelled.countDown()

  private val isCancelled: Boolean get() = cancelled.count == 0L

  private fun requireWanted(answer: String?) {
    if (isCancelled) throw ended("was given up, because the application ends", answer)
  }

  /** `null` when it is ready, and when the client was closed after [cancel]. */
  private fun whyNotReady(): String? = try {
    val readiness = client.ready()
    if (readiness.ready) null else "not ready${readiness.reasons.joinToString("; ", prefix = ": ").takeIf { readiness.reasons.isNotEmpty() }.orEmpty()}"
  } catch (e: ZenBpmException.Unavailable) {
    e.message
  } catch (e: ZenBpmException) {
    throw ended("ended at once, because repeating the question cannot change the answer", e.message)
  } catch (e: IllegalStateException) {
    // The client is closed. Whoever ends the application gives up the wait first.
    if (isCancelled) null else throw e
  }

  private fun pause(time: Duration, answer: String) {
    try {
      if (!time.isNegative) cancelled.await(time.toNanos(), TimeUnit.NANOSECONDS)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw ended("was interrupted", answer)
    }
  }

  private fun ended(how: String, answer: String?) =
    ZenBpmNotReadyException("The wait for the engine at $address $how.${answer?.let { " Its last answer was: $it" }.orEmpty()}")

  /** The commit and not the version decides, because the version is that of the last release. What it says never keeps an application from starting. */
  private fun logEngine(waited: Duration) {
    val status = try {
      client.status()
    } catch (e: RuntimeException) {
      if (isCancelled) return
      return logger.warn { "PROCESS-ENGINE-ZENBPM-016: The engine at $address is ready, but does not say which one it is: ${e.message ?: e}" }
    }
    logger.info { "PROCESS-ENGINE-ZENBPM-014: The engine at $address is ready after $waited. It has version ${status.version} and commit ${status.commit}." }
    if (!status.isTested()) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-015: The engine at $address was built from commit '${status.commit}', and this version of the adapter was tested with $testedCommit. Another engine may answer " +
          "differently, so test your processes with it."
      }
    }
  }

  // The engine shortens the commit. A very short one, or none, would begin every other.
  private fun EngineStatus.isTested() = commit.length >= SHORTEST_COMMIT && testedCommit.startsWith(commit, ignoreCase = true)

  private fun since(nanos: Long) = Duration.ofMillis(Duration.ofNanos(System.nanoTime() - nanos).toMillis())

  internal companion object {
    private const val SHORTEST_COMMIT = 7

    /** The commit the build of this version ran its tests against. */
    fun testedCommit(): String = checkNotNull(ZenBpmEngineWait::class.java.getResourceAsStream("tested-engine.properties")) { "The jar of the client is incomplete." }
      .use { Properties().apply { load(it) } }.getProperty("commit")
  }
}

/** The engine did not become ready, and so the application cannot do its work. */
class ZenBpmNotReadyException(message: String) : RuntimeException(message)
