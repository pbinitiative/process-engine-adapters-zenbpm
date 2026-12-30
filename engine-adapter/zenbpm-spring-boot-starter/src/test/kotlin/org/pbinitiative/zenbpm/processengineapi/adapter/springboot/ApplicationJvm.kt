/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** An application without a web server, in a JVM of its own. */
internal object MainOfTheTest {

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

/**
 * Starts [MainOfTheTest] on the shared engine.
 *
 * @param without what is not on its class path, as the beginnings of names of jars
 */
internal class ApplicationJvm(vararg properties: String, without: List<String> = emptyList()) : AutoCloseable {

  val output: MutableList<String> = CopyOnWriteArrayList()

  private val classPath = System.getProperty("java.class.path").split(File.pathSeparator).filterNot { jar -> without.any { File(jar).name.startsWith(it) } }
  private val process = ZenBpmEngineContainer.shared().let { engine ->
    ProcessBuilder(
      "${System.getProperty("java.home")}/bin/java", "-cp", classPath.joinToString(File.pathSeparator), MainOfTheTest::class.java.name,
      "engine.rest-address=${engine.restAddress}", "engine.grpc-address=${engine.grpcAddress}", *properties,
    ).redirectErrorStream(true).start()
  }
  private val reading = thread(isDaemon = true) { process.inputReader().forEachLine { output += it } }

  /** Waits until the application has started, or its JVM has ended. */
  fun awaitStart() {
    eventually { "STARTED" in output || !process.isAlive }
    check("STARTED" in output) { output.joinToString("\n") }
  }

  fun closeApplication() = process.outputWriter().use { it.write("close\n") }

  /** The exit code, or `null` when the JVM has not ended within so many [seconds]. */
  fun exitCode(seconds: Long): Int? = if (process.waitFor(seconds, TimeUnit.SECONDS)) process.exitValue().also { reading.join() } else null

  override fun close() {
    process.destroyForcibly()
  }
}
