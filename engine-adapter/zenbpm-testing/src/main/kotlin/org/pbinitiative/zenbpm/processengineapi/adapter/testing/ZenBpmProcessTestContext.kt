/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.testing.api.ProcessTestAssertApi
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestCapabilities
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestDiagnostics
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestPayloadApi
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestQueryApi
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestRuntimeApis
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmEngineWait
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ConcurrentSubscriptionRepository
import org.pbinitiative.zenbpm.processengineapi.adapter.task.JobEnricher
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenDeliveries
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenUserTasks
import org.pbinitiative.zenbpm.processengineapi.adapter.task.PullUserTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ServiceTaskDeliveryConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.task.SubscribingServiceTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSnapshots
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private val logger = KotlinLogging.logger {}

/**
 * The adapter as one test uses it, on an engine that other tests use as well: an application instance of its own, with a client id of its own and both deliveries, which is closed after the test.
 *
 * It does what the Spring Boot starter does for an application, but for the looks at the user tasks. There is no clock for them: every query and every attempt of an assertion looks once,
 * see decision 49 in the repository's DECISIONS.md. The handlers of user tasks therefore run on the thread of the test.
 *
 * @param mayMoveTimers whether the engine runs in test mode
 */
internal class ZenBpmProcessTestContext private constructor(
  restAddress: String,
  grpcAddress: String,
  private val mayMoveTimers: Boolean,
  settings: ZenBpmProcessTestSettings,
) : ProcessTestContext {

  private val polling = settings.polling

  // The engine refuses a second stream with the same client id.
  private val configuration = ZenBpmClientConfiguration(restAddress, grpcAddress, clientId = "process-test-${UUID.randomUUID()}")
  private val client = ZenBpmRestClient(configuration)
  private val testCalls = TestEngineCalls(configuration.restAddress)
  private val engineWait = ZenBpmEngineWait(client, configuration.restAddress)

  // One virtual thread per command, see decision 39 in the repository's DECISIONS.md.
  private val executor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()
  private val commands = EngineCommands(client, ZenBpmCommandRetry(polling.timeout), executor)

  private val started = StartedInstances()
  private val subscriptions = ConcurrentSubscriptionRepository()
  private val enricher = JobEnricher(commands.calls)
  private val openDeliveries = OpenDeliveries()
  private val openUserTasks = OpenUserTasks(subscriptions, keepsAll = true)
  private val userTasks = PullUserTaskDelivery(commands.calls, subscriptions, openUserTasks, settings.userTaskJobTypes, enricher)
  private val serviceTasks = SubscribingServiceTaskDelivery(
    ZenBpmJobStream(configuration), commands.calls, configuration.clientId, subscriptions, openDeliveries, ServiceTaskDeliveryConfiguration(shutdownGrace = PATIENCE), enricher,
  )

  private val reader = InstanceReader(commands.calls)
  private val rest = EngineAtRest(reader, polling.timeout)
  private val runtime = ZenBpmRuntimeApis(commands, started, rest, subscriptions, listOf(serviceTasks), settings.userTaskJobTypes, openDeliveries, openUserTasks)
  private val snapshots = TaskSnapshots(commands.calls, enricher, openUserTasks)
  private val finder = TaskFinder(reader, snapshots, started)
  private val query = ZenBpmQueryApi(userTasks, reader, finder)
  private val assertions = ZenBpmAssertApi(reader, finder, Eventually(polling, userTasks::refresh))
  private val payloads = ZenBpmPayloadApi(commands.calls, snapshots)

  private val closed = AtomicBoolean()

  override fun qualifier(): String = ZenBpmProcessTestInitializer.QUALIFIER
  override fun runtime(): ProcessTestRuntimeApis = runtime
  override fun query(): ProcessTestQueryApi = query
  override fun assertions(): ProcessTestAssertApi = assertions
  override fun payloads(): ProcessTestPayloadApi = payloads
  override fun diagnostics(): ProcessTestDiagnostics = ProcessTestDiagnostics(polling)

  override fun capabilities(): ProcessTestCapabilities = object : ProcessTestCapabilities {

    override fun supportsTimeTravel(): Boolean = mayMoveTimers

    /**
     * The timers move and the time does not. They are those of **every** instance on the engine and of every process that begins with a timer, so no other test may use the engine
     * meanwhile. The instances of the test come to rest first: a timer that is created a moment later would wait its full time.
     */
    override fun timePasses(duration: Duration) {
      require(!duration.isNegative) { "Time cannot pass by $duration." }
      if (!mayMoveTimers) throw UnsupportedOperationException(
        "The timers of the engine at ${configuration.restAddress} are not moved. If it runs with CLUSTER_ENGINE_TEST_MODE=true, set '${ZenBpmProcessTestSettings.TEST_MODE}=true' for the test."
      )
      if (duration.isZero) return
      rest.await(started::all)
      testCalls.advanceTimers(duration)
    }
  }

  /** @param awaitsEngine whether nobody has seen that the engine is ready, and is the one the adapter was tested with */
  private fun begin(awaitsEngine: Boolean) {
    if (awaitsEngine) engineWait.awaitReady(polling.timeout)
    serviceTasks.start()
  }

  /**
   * Ends what the test began. The instances it started are cancelled last, so that one whose start was under way is known by then. That fails nothing: it would hide why the test failed.
   *
   * An instance the test did not start itself stays: one that a timer or a correlated message started, and one whose start failed although the engine has stored it.
   */
  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    var interrupted = false
    fun step(what: String, end: () -> Unit) {
      try {
        end()
      } catch (e: Exception) {
        if (e is InterruptedException) interrupted = true
        logger.warn(e) { "PROCESS-ENGINE-ZENBPM-500: $what did not end as it should at the end of a process test." }
      }
      // JUnit interrupts a test that takes too long, and the next steps would wait for nothing.
      if (Thread.interrupted()) interrupted = true
    }
    // The order matters, and so does that each step is taken whatever became of the one before.
    step("The delivery of user tasks", userTasks::close)
    step("The delivery of service tasks", serviceTasks::close)
    step("The commands", ::endCommands)
    step("The process instances of the test", ::cancelInstances)
    // The client must not be closed under a wait that still runs.
    step("The wait for the engine", engineWait::cancel)
    step("The client", client::close)
    step("The calls of the test", testCalls::close)
    if (interrupted) Thread.currentThread().interrupt()
  }

  private fun endCommands() {
    executor.shutdown()
    if (executor.awaitTermination(PATIENCE.toMillis(), TimeUnit.MILLISECONDS)) return
    logger.warn { "PROCESS-ENGINE-ZENBPM-501: Commands of a process test are still under way $PATIENCE after its end, and are given up. An instance one of them starts is not cancelled." }
    executor.shutdownNow()
    // Their futures fail before the client goes away under them.
    executor.awaitTermination(1, TimeUnit.SECONDS)
  }

  private fun cancelInstances() = started.all.forEach { key ->
    testCalls.cancel(key)?.let { reason ->
      logger.warn { "PROCESS-ENGINE-ZENBPM-502: The process instance $key of a process test could not be cancelled and may disturb the next one. $reason" }
    }
  }

  companion object {

    /** How long the end of a test waits for its handlers and commands. A handler that hangs is a mistake of the test, so it is not long. */
    private val PATIENCE: Duration = Duration.ofSeconds(5)

    /**
     * The context of one test. When it cannot be opened, nothing of it is left.
     *
     * @param sharedEngine the container all tests of this JVM share, for an image or, with `null`, for the one the adapter is tested against
     */
    fun open(
      settings: ZenBpmProcessTestSettings,
      sharedEngine: (DockerImageName?) -> ZenBpmEngineContainer = { image -> image?.let(ZenBpmEngineContainer::shared) ?: ZenBpmEngineContainer.shared() },
    ): ZenBpmProcessTestContext {
      val engine = settings.engine
      val context = when (engine) {
        is TestedEngine.Running -> ZenBpmProcessTestContext(engine.restAddress, engine.grpcAddress, engine.testMode, settings)
        is TestedEngine.InContainer -> sharedEngine(engine.image).let { ZenBpmProcessTestContext(it.restAddress, it.grpcAddress, true, settings) }
      }
      try {
        // Of the pinned image in a container both are known.
        context.begin(awaitsEngine = engine !is TestedEngine.InContainer || engine.image != null)
      } catch (e: Throwable) {
        context.close()
        throw e
      }
      return context
    }
  }
}
