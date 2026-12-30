/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.testing.config.ProcessTestPollingConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmTaskSubscriptionApiImpl
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.time.format.DateTimeParseException

/** Which engine a test runs on. */
internal sealed interface TestedEngine {

  /** One in a container. @property image `null` for the one the adapter is tested against */
  class InContainer(val image: DockerImageName?) : TestedEngine

  /** One that somebody else started. @property testMode whether its timers may be moved */
  class Running(val restAddress: String, val grpcAddress: String, val testMode: Boolean) : TestedEngine
}

/** What a test class set, see [ZenBpmProcessTestInitializer]. */
internal class ZenBpmProcessTestSettings(
  val engine: TestedEngine = TestedEngine.InContainer(null),
  val polling: ProcessTestPollingConfiguration = ProcessTestPollingConfiguration(Duration.ofMillis(100), Duration.ofSeconds(15)),
  val userTaskJobTypes: Set<String> = setOf(ZenBpmTaskSubscriptionApiImpl.DEFAULT_USER_TASK_JOB_TYPE),
) {

  companion object {
    private const val PREFIX = "zenbpm."
    const val IMAGE = "${PREFIX}image"
    const val REST_ADDRESS = "${PREFIX}rest-address"
    const val GRPC_ADDRESS = "${PREFIX}grpc-address"
    const val TEST_MODE = "${PREFIX}test-mode"
    const val TIMEOUT = "${PREFIX}timeout"
    const val POLL_INTERVAL = "${PREFIX}poll-interval"
    const val USER_TASK_JOB_TYPES = "${PREFIX}user-task-job-types"

    private val ALL = listOf(IMAGE, REST_ADDRESS, GRPC_ADDRESS, TEST_MODE, TIMEOUT, POLL_INTERVAL, USER_TASK_JOB_TYPES)

    /**
     * Reads the settings. A name that begins with `zenbpm.` and is none of them is refused. Any other is left alone: a property provider may hand over the properties of a
     * whole application.
     */
    fun from(configuration: Map<String, String>): ZenBpmProcessTestSettings {
      val unknown = configuration.keys.filter { it.startsWith(PREFIX) && it !in ALL }
      require(unknown.isEmpty()) { "Unknown settings for process tests on ZenBPM: ${unknown.joinToString()}. There are ${ALL.joinToString()}." }
      val defaults = ZenBpmProcessTestSettings()
      return ZenBpmProcessTestSettings(
        engine = engine(configuration),
        polling = ProcessTestPollingConfiguration(
          pollInterval = configuration.read(POLL_INTERVAL, read = ::duration) ?: defaults.polling.pollInterval,
          timeout = configuration.read(TIMEOUT, read = ::duration) ?: defaults.polling.timeout,
        ),
        userTaskJobTypes = configuration.read(USER_TASK_JOB_TYPES, read = ::names) ?: defaults.userTaskJobTypes,
      )
    }

    private fun engine(configuration: Map<String, String>): TestedEngine {
      val image = configuration.read(IMAGE) { DockerImageName.parse(it).apply { assertValid() } }
      // The client knows what an address looks like. It is asked about one at a time, so that the text names the right setting.
      val rest = configuration.read(REST_ADDRESS, quotes = false) { ZenBpmClientConfiguration(it, "localhost:1", "settings").restAddress }
      val grpc = configuration.read(GRPC_ADDRESS, quotes = false) { ZenBpmClientConfiguration("http://localhost:1", it, "settings").grpcAddress }
      val testMode = configuration.read(TEST_MODE) { requireNotNull(it.toBooleanStrictOrNull()) { "It is neither true nor false." } }
      if (rest == null && grpc == null) {
        require(testMode == null) { "The setting '$TEST_MODE' is about an engine that already runs, and needs '$REST_ADDRESS' and '$GRPC_ADDRESS'. The engine in the container always runs in test mode." }
        return TestedEngine.InContainer(image)
      }
      require(rest != null && grpc != null) { "The settings '$REST_ADDRESS' and '$GRPC_ADDRESS' belong together, and '${if (rest == null) REST_ADDRESS else GRPC_ADDRESS}' is missing." }
      require(image == null) { "The setting '$IMAGE' starts an engine, and '$REST_ADDRESS' names one that already runs. Leave one of them out." }
      return TestedEngine.Running(rest, grpc, testMode ?: false)
    }

    /** @param quotes `false` for a value that may carry a password. The client quotes an address where it has none. */
    private fun <T : Any> Map<String, String>.read(name: String, quotes: Boolean = true, read: (String) -> T): T? = this[name]?.let { value ->
      try {
        require(value.isNotBlank()) { "It is blank." }
        read(value.trim())
      } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("The setting '$name' cannot be ${if (quotes) "'$value'" else "used"}. ${e.message}", e)
      }
    }

    private fun duration(value: String): Duration {
      val duration = try {
        Duration.parse(value)
      } catch (e: DateTimeParseException) {
        throw IllegalArgumentException("It is no duration such as PT15S or PT0.1S.", e)
      }
      require(duration > Duration.ZERO) { "It is not positive." }
      return duration
    }

    private fun names(value: String): Set<String> = value.split(',').map { it.trim() }.toSet()
      .also { names -> require(names.none { it.isEmpty() }) { "One of the names is blank." } }
  }
}
