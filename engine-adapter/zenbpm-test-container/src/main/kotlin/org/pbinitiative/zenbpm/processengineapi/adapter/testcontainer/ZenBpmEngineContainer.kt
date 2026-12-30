/*
 * Copyright 2026 Phactum Softwareentwicklung GmbH
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, adapted there from vanillabp/camunda8-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import com.github.dockerjava.api.command.InspectContainerResponse
import com.github.dockerjava.api.exception.NotFoundException
import org.slf4j.LoggerFactory
import org.testcontainers.containers.ContainerLaunchException
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.output.OutputFrame
import org.testcontainers.containers.wait.strategy.AbstractWaitStrategy
import org.testcontainers.utility.DockerImageName
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

// What the engine prints until its first restart, at DEBUG: it is much, and wanted only where somebody switches this logger on.
// 'logs' of the container always has all of it.
private val engineLog = LoggerFactory.getLogger("zenbpm-engine")

private const val REST_PORT = 8080
private const val GRPC_PORT = 9090

/**
 * The ZenBPM engine for tests: one node, in the engine's test mode. Without an [image] it is started from the one this version
 * of the adapter is tested against. Which image that is: see decision 6 in the repository's DECISIONS.md. Why there is no mock
 * instead: see decision 33 in the repository's DECISIONS.md.
 *
 * Most tests take [shared], one engine for the whole test JVM. A test that stops or restarts the engine, or that moves its
 * timers while other tests run, creates a container of its own.
 */
class ZenBpmEngineContainer(private val image: DockerImageName) : GenericContainer<ZenBpmEngineContainer>(image) {

  /** An engine of the tested image, not started yet. */
  constructor() : this(pinnedImage())

  @Volatile
  private var infoAfterRestart: InspectContainerResponse? = null

  init {
    withExposedPorts(REST_PORT, GRPC_PORT)
    withEnv("REST_API_ADDR", ":$REST_PORT")
    withEnv("GRPC_API_ADDR", ":$GRPC_PORT")
    // One node that elects itself leader. It is the engine's default today, and written here so that a new default does not
    // make a test wait for nodes that never come.
    withEnv("CLUSTER_RAFT_BOOTSTRAP_EXPECT", "1")
    // The engine looks for due timers every ten seconds by default, which a test with a timer would spend waiting.
    withEnv("POLL_TIMER_DELAY_SECONDS", "1")
    // Allows the call that advances the waiting timers.
    withEnv("CLUSTER_ENGINE_TEST_MODE", "true")
    // Ended instances are kept, so that a test can still read them. The default today, written here for the same reason.
    withEnv("PERSISTENCE_INSTANCE_HISTORY_TTL", "0")
    withLogConsumer(::log)
    waitingFor(EngineReady())
    // Now and then a fresh node gives up its own bootstrap ("failed to bootstrap cluster: boot timeout") and ends. The next
    // container boots.
    withStartupAttempts(3)
  }

  /** Where the engine answers REST calls, without a path. Another address after a [restart]. */
  val restAddress: String
    get() = "http://$host:${getMappedPort(REST_PORT)}"

  /** Where the engine answers gRPC calls, as `host:port`, without TLS. Another address after a [restart]. */
  val grpcAddress: String
    get() = "$host:${getMappedPort(GRPC_PORT)}"

  /**
   * Stops the engine and starts the same container again, and returns when the engine is ready. What it stored is still there;
   * `stop()` and `start()` would create a new container without it.
   *
   * Docker gives the container new ports, so [restAddress] and [grpcAddress] change. Put a [TcpRelay] in between where
   * something has to find the engine at its old address.
   */
  fun restart() {
    check(isRunning) { "Only a running engine can be restarted." }
    dockerClient.stopContainerCmd(containerId).exec()
    dockerClient.startContainerCmd(containerId).exec()
    // Testcontainers read the ports when it started the container, and does not look again.
    infoAfterRestart = infoWithPorts()
    waitUntilContainerStarted()
  }

  // Docker may answer before it has mapped the ports. Testcontainers waits for them in the same way after its own start.
  private fun infoWithPorts(): InspectContainerResponse {
    val deadline = Instant.now() + Duration.ofSeconds(10)
    while (true) {
      val info = currentContainerInfo
      val mapped = info.networkSettings.ports.bindings.filterValues { !it.isNullOrEmpty() }.keys.map { it.port }
      if (mapped.containsAll(listOf(REST_PORT, GRPC_PORT)) || info.state.running != true) {
        return info
      }
      check(Instant.now() < deadline) { "Docker did not map the ports of the restarted engine." }
      Thread.sleep(50)
    }
  }

  override fun stop() {
    super.stop()
    infoAfterRestart = null
  }

  override fun getContainerInfo(): InspectContainerResponse? = infoAfterRestart ?: super.getContainerInfo()

  override fun doStart() {
    requireImageThatIsOnlyLocal()
    super.doStart()
  }

  // Testcontainers would look for the image on Docker Hub, fail after two minutes and blame the network or a login.
  private fun requireImageThatIsOnlyLocal() {
    if (image.registry.isNotEmpty() || image.repository.contains('/')) {
      return
    }
    try {
      dockerClient.inspectImageCmd(image.asCanonicalNameString()).exec()
    } catch (e: NotFoundException) {
      throw ContainerLaunchException(
        "The engine image '${image.asCanonicalNameString()}' is not on this machine, and no registry has it. " +
          "Build it with 'bin/build-engine-image.sh' in the repository of the adapter.",
        e
      )
    }
  }

  companion object {

    // One engine per image. The failure is kept as well: otherwise every test class of a JVM would wait for an engine that does
    // not come up.
    private val sharedEngines = ConcurrentHashMap<String, Lazy<Result<ZenBpmEngineContainer>>>()

    /**
     * The engine all tests of this JVM share, started by the first call. It runs until the JVM ends; do not stop or restart it.
     * It is never cleaned, so each test uses process ids and message names of its own.
     *
     * @param image each image has a shared engine of its own
     */
    @JvmStatic
    @JvmOverloads
    fun shared(image: DockerImageName = pinnedImage()): ZenBpmEngineContainer =
      // Started outside the map, which would hold up the other images meanwhile.
      sharedEngines.computeIfAbsent(image.asCanonicalNameString()) { lazy { runCatching { ZenBpmEngineContainer(image).apply { start() } } } }.value.getOrThrow()

    /** The image an engine starts from when nobody names another. */
    @JvmStatic
    fun pinnedImage(): DockerImageName = DockerImageName.parse(EnginePin.image)

    /** The full commit the image was built from. The engine reports its first 12 characters. */
    @JvmStatic
    fun pinnedCommit(): String = EnginePin.commit

    private fun log(frame: OutputFrame) {
      val line = frame.utf8StringWithoutLineEnding
      if (line.isNotEmpty()) {
        engineLog.debug(line)
      }
    }
  }
}

/**
 * Waits until the engine answers ready, which it does once it is the leader and its partitions are initialised. Unlike the
 * strategy of Testcontainers it notices when the container has ended, and does not wait for it any longer. An engine that ends
 * within its first moments does not get here: Testcontainers waits for the ports first, and gives up after a few seconds.
 */
private class EngineReady : AbstractWaitStrategy() {

  init {
    // It takes seven seconds on a laptop.
    withStartupTimeout(Duration.ofMinutes(2))
  }

  override fun waitUntilReady() {
    val deadline = Instant.now() + startupTimeout
    while (!isReady()) {
      if (!waitStrategyTarget.isRunning) {
        throw ContainerLaunchException("The engine ended before it was ready. The end of its log:\n${endOfLog()}")
      }
      if (Instant.now() > deadline) {
        throw ContainerLaunchException("The engine did not answer ready within $startupTimeout. The end of its log:\n${endOfLog()}")
      }
      Thread.sleep(100)
    }
  }

  private fun endOfLog(): String = waitStrategyTarget.logs.takeLast(4_000)

  private fun isReady(): Boolean {
    val address = "http://${waitStrategyTarget.host}:${waitStrategyTarget.getMappedPort(REST_PORT)}/system/health/ready"
    val connection = URI(address).toURL().openConnection() as HttpURLConnection
    return try {
      connection.connectTimeout = 1_000
      connection.readTimeout = 5_000
      connection.responseCode == HttpURLConnection.HTTP_OK
    } catch (e: IOException) {
      // not listening yet, or not any more
      false
    } finally {
      connection.disconnect()
    }
  }
}
