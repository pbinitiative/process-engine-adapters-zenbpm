/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** An application without a web server, in a JVM of its own. */
internal object KeepAliveMain {

  /** Ends the application when a line comes in. */
  @JvmStatic
  fun main(properties: Array<String>) {
    val application = ApplicationOfTheTest.start(*properties)
    println("STARTED")
    thread(isDaemon = true) {
      if (readlnOrNull() != null) application.close()
    }
  }
}

/** Whether a JVM ends depends on all of its threads, so each test has one of its own. */
internal class KeepAliveIT {

  private lateinit var process: Process
  private val started = CountDownLatch(1)

  private fun start(vararg properties: String) {
    val engine = ZenBpmEngineContainer.shared()
    process = ProcessBuilder(
      "${System.getProperty("java.home")}/bin/java", "-cp", System.getProperty("java.class.path"), KeepAliveMain::class.java.name,
      "engine.rest-address=${engine.restAddress}", "engine.grpc-address=${engine.grpcAddress}", *properties,
    ).redirectErrorStream(true).start()
    thread(isDaemon = true) {
      process.inputReader().forEachLine {
        println("  $it")
        if (it == "STARTED") started.countDown()
      }
    }
    assertThat(started.await(60, TimeUnit.SECONDS)).describedAs("started").isTrue()
  }

  @AfterEach
  fun end() {
    process.destroyForcibly()
  }

  @Test
  fun `an application stays while tasks are delivered to it, and ends when it is closed`() {
    start()

    assertThat(process.waitFor(4, TimeUnit.SECONDS)).describedAs("ended by itself").isFalse()
    process.outputWriter().use { it.write("close\n") }

    assertThat(process.waitFor(30, TimeUnit.SECONDS)).describedAs("ended when it was closed").isTrue()
    assertThat(process.exitValue()).isZero()
  }

  @Test
  fun `user tasks alone keep it as well`() {
    start("service-tasks.delivery-strategy=CUSTOM")

    assertThat(process.waitFor(4, TimeUnit.SECONDS)).describedAs("ended by itself").isFalse()
  }

  @Test
  fun `an application the adapter delivers nothing to ends when it is done`() {
    start("service-tasks.delivery-strategy=CUSTOM", "user-tasks.delivery-strategy=DISABLED")

    assertThat(process.waitFor(30, TimeUnit.SECONDS)).describedAs("ended by itself").isTrue()
    assertThat(process.exitValue()).isZero()
  }
}
