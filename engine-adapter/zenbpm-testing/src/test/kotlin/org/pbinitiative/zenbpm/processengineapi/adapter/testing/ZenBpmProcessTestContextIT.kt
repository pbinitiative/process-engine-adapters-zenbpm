/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeout
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmNotReadyException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** What a test gets, and what it leaves behind. The JVM runs one test at a time, so these may move the timers of the engine they share. */
internal class ZenBpmProcessTestContextIT {

  // The timers

  @Test
  fun `after five minutes have passed, an instance that waited for them has moved on without a wait in the test`() {
    processTest {
      val process = deployed("waits-for-timer")
      val instance = start(process)
      eventually { standsAt(instance, "wait") }

      assertThat(capabilities().supportsTimeTravel()).isTrue()
      capabilities().timePasses(Duration.ofMinutes(4))
      assertThat(standsAt(instance, "wait")).isTrue()
      capabilities().timePasses(Duration.ofSeconds(59).plusMillis(1))

      assertThat(standsAt(instance, "task")).isTrue()
    }
  }

  @Test
  fun `a time that is no time moves nothing, and a negative one is refused`() {
    withoutTestMode { engine ->
      processTest(*running(engine), "zenbpm.test-mode" to "true") {
        // This engine would refuse any call.
        capabilities().timePasses(Duration.ZERO)

        assertThatThrownBy { capabilities().timePasses(Duration.ofMillis(-1)) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PT-0.001S")
      }
    }
  }

  @Test
  fun `on an engine without the test mode no time passes, and the text names its setting`() {
    withoutTestMode { engine ->
      processTest(*running(engine), "zenbpm.test-mode" to "true") {
        assertThatThrownBy { capabilities().timePasses(Duration.ofMinutes(5)) }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("CLUSTER_ENGINE_TEST_MODE=true")
      }
    }
  }

  @Test
  fun `the timers of an engine that runs are not moved unless the test says that they may be`() {
    val process = SharedEngine.client.run { TestModel.bpmn("waits-for-timer").also { deployProcess(it.content) } }
    processTest(*running(ZenBpmEngineContainer.shared())) {
      val instance = start(process)
      eventually { standsAt(instance, "wait") }

      assertThat(capabilities().supportsTimeTravel()).isFalse()
      assertThatThrownBy { capabilities().timePasses(Duration.ofMinutes(5)) }.isInstanceOf(UnsupportedOperationException::class.java).hasMessageContaining("zenbpm.test-mode")

      assertThat(standsAt(instance, "wait")).isTrue()
    }
  }

  @Test
  fun `the time itself stays, and with it the pause before a next attempt`() {
    processTest {
      val process = deployed("service-task")
      val tasks = LinkedBlockingQueue<TaskInformation>()
      subscribe(TaskType.EXTERNAL, process.id) { task, _ -> tasks += task }
      val instance = start(process)
      runtime().serviceTaskCompletionApi().failTask(FailTaskCmd(tasks.poll(30, TimeUnit.SECONDS)!!.taskId, "not now", null, 2, Duration.ofMinutes(5))).get()
      val before = nextAttempt(instance)

      capabilities().timePasses(Duration.ofMinutes(10))

      assertThat(nextAttempt(instance)).isEqualTo(before).isAfter(Instant.now().plusSeconds(200))
      assertThat(tasks).isEmpty()
    }
  }

  @Test
  fun `an instance that a timer started stays after the test`() {
    lateinit var process: TestModel
    processTest {
      process = TestModel.bpmn("waits-for-timer")
        .with("<bpmn:outgoing>to-wait</bpmn:outgoing>", """<bpmn:outgoing>to-wait</bpmn:outgoing><bpmn:timerEventDefinition><bpmn:timeCycle>R2/PT10M</bpmn:timeCycle></bpmn:timerEventDefinition>""")
        .also(::deploy)

      capabilities().timePasses(Duration.ofMinutes(25))
    }

    fun instances() = SharedEngine.client.instances(InstanceFilter(bpmnProcessId = process.id)).items
    // One for the call, and not one for each round the cycle would have made.
    assertThat(instances()).singleElement().matches { it.state == ProcessInstanceState.ACTIVE }
    // Its rounds are over with that, so no later test sets it off.
    processTest { capabilities().timePasses(Duration.ofMinutes(25)) }
    assertThat(instances()).hasSize(1)
    SharedEngine.requests.cancel(instances().single().key)
  }

  private fun nextAttempt(instanceId: String): Instant =
    Instant.parse(Regex("\"retryAt\":\"([^\"]+)\"").find(SharedEngine.requests.get("/v1/jobs?processInstanceKey=$instanceId").body())!!.groupValues[1])

  // The engine

  @Test
  fun `a test on an engine that already runs starts no container`() {
    withoutTestMode { engine ->
      val settings = ZenBpmProcessTestSettings.from(mapOf(*running(engine)))
      ZenBpmProcessTestContext.open(settings, sharedEngine = { error("A container was asked for.") }).use { context ->
        val process = context.deployed("service-task")
        val instance = context.start(process)
        context.subscribe(TaskType.EXTERNAL, process.id) { task, _ -> context.complete(task) }

        context.assertions().processIsFinished(instance, emptyMap())

        assertThat(EngineRequests(engine.restAddress).get("/v1/process-instances/$instance").body()).contains("\"state\":\"completed\"")
      }
    }
  }

  @Test
  fun `an engine that is not there fails the test within its timeout, and nothing is left`() {
    val before = threads()
    val gone = FakeEngine(200).also { it.close() }.address

    assertTimeout(Duration.ofSeconds(20)) {
      assertThatThrownBy { context("zenbpm.rest-address" to gone, "zenbpm.grpc-address" to "localhost:1", "zenbpm.timeout" to "PT0.2S") }
        .isInstanceOf(ZenBpmNotReadyException::class.java).hasMessageContaining(gone)
    }

    // A thread that was told to end is there for a moment longer. That of a client nobody closed lives until the garbage collector finds it, so not much longer.
    eventually(Duration.ofSeconds(10)) { (threads() - before).isEmpty() }
  }

  @Test
  fun `the engine of an image that is named is started`() {
    val image = ZenBpmEngineContainer.pinnedImage().asCanonicalNameString()

    val asked = mutableListOf<String?>()

    val log = logged {
      ZenBpmProcessTestContext.open(ZenBpmProcessTestSettings.from(mapOf("zenbpm.image" to image))) { named ->
        asked += named?.asCanonicalNameString()
        ZenBpmEngineContainer.shared(named!!)
      }.use { assertThat(it.start(it.deployed("service-task"))).isNotBlank() }
    }

    assertThat(asked).containsExactly(image)
    // Of another image nobody knows whether it is ready, and whether it is the engine the adapter was tested with. This says both.
    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-014")
  }

  // The end

  @Test
  fun `after the end no instance of the test is active, whatever became of it, and the others are`() {
    val process = SharedEngine.client.run { TestModel.bpmn("service-task").also { deployProcess(it.content) } }
    val ofSomebodyElse = SharedEngine.client.startInstance(process.id).key
    val started = mutableListOf<String>()
    processTest {
      val calling = TestModel.bpmn("has-child-processes").with("called-process", process.id).also(::deploy)
      started += start(calling)
      listOf("service-task", "no-way-out", "user-task", "waits-for-timer").mapTo(started) { start(deployed(it)) }
      started += start(process)
      eventually { SharedEngine.state(started[2]) == ProcessInstanceState.FAILED }
    }

    assertThat(started.map(SharedEngine::state)).containsOnly(ProcessInstanceState.TERMINATED)
    val below = SharedEngine.client.instances(InstanceFilter(parentProcessInstanceKey = started[0].toLong(), includeChildProcesses = true)).items
    assertThat(below).hasSize(2).allMatch { it.state == ProcessInstanceState.TERMINATED }
    assertThat(SharedEngine.state("$ofSomebodyElse")).isEqualTo(ProcessInstanceState.ACTIVE)
    SharedEngine.requests.cancel(ofSomebodyElse)
  }

  @Test
  fun `an instance whose start was under way at the end is not left behind`() {
    val process = SharedEngine.client.run { TestModel.bpmn("service-task").also { deployProcess(it.content) } }

    processTest {
      repeat(20) { runtime().startProcessApi().startProcess(StartProcessByDefinitionCmd(process.id, emptyMap())) }
    }

    val left = SharedEngine.client.instances(InstanceFilter(bpmnProcessId = process.id)).items
    assertThat(left).hasSize(20).allMatch { it.state == ProcessInstanceState.TERMINATED }
  }

  @Test
  fun `instances that have ended are no warning, and a second end does nothing`() {
    val context = context()
    val process = context.deployed("service-task")
    val cancelled = context.start(process)
    SharedEngine.requests.cancel(cancelled.toLong())

    val log = logged {
      context.close()
      context.close()
    }

    assertThat(log).doesNotContain("PROCESS-ENGINE-ZENBPM-50")
  }

  @Test
  fun `a handler that hangs keeps neither the end nor the cleaning away`() {
    val release = CountDownLatch(1)
    lateinit var instance: String
    try {
      assertTimeout(Duration.ofSeconds(30)) {
        processTest {
          val process = deployed("service-task")
          val reached = CountDownLatch(1)
          subscribe(TaskType.EXTERNAL, process.id) { _, _ ->
            reached.countDown()
            release.await()
          }
          instance = start(process)
          assertThat(reached.await(20, TimeUnit.SECONDS)).describedAs("the handler was called").isTrue()
        }
      }
    } finally {
      release.countDown()
    }

    assertThat(SharedEngine.state(instance)).isEqualTo(ProcessInstanceState.TERMINATED)
  }

  @Test
  fun `a test whose engine has gone ends all the same, and says which instance may still be there`() {
    val before = threads()
    lateinit var instance: String

    val log = logged {
      behindRelay { context, relay ->
        instance = context.start(context.deployed("service-task"))
        relay.cut()
        // It repeats itself for as long as an assertion does, which is longer than the end waits for it.
        val late = context.runtime().startProcessApi().startProcess(StartProcessByDefinitionCmd("late", emptyMap()))

        assertTimeout(Duration.ofSeconds(20)) { context.close() }

        assertThat(late).isCompletedExceptionally()
      }
    }

    assertThat(log).contains("PROCESS-ENGINE-ZENBPM-501", "PROCESS-ENGINE-ZENBPM-502: The process instance $instance")
    eventually(Duration.ofSeconds(10)) { (threads() - before).isEmpty() }
    SharedEngine.requests.cancel(instance.toLong())
  }

  @Test
  fun `an engine that is away for a moment fails no assertion, and one that stays away fails it with that reason`() {
    behindRelay("zenbpm.timeout" to "PT5S") { context, relay ->
      val instance = context.start(context.deployed("service-task"))
      relay.cut()
      Thread.startVirtualThread {
        Thread.sleep(500)
        relay.restoreTo(REST)
      }
      context.assertions().processWaitsInElement(instance, "task", emptyMap())

      relay.cut()
      assertThatThrownBy { context.assertions().processIsFinished(instance, emptyMap()) }.isInstanceOf(AssertionError::class.java).hasMessageContaining("The engine could not be asked").hasMessageContaining("PT5S")
      relay.restoreTo(REST)
    }
  }

  /** The shared engine, reached through a relay the test can cut. The context is closed after it. */
  private fun behindRelay(vararg settings: Pair<String, String>, test: (ProcessTestContext, TcpRelay) -> Unit) {
    TcpRelay.to(REST).use { relay ->
      context("zenbpm.rest-address" to "http://${relay.address}", "zenbpm.grpc-address" to ZenBpmEngineContainer.shared().grpcAddress, *settings).use { test(it, relay) }
    }
  }

  @Test
  fun `a test that was interrupted ends like any other, and stays interrupted`() {
    val context = context()
    val waiting = context.start(context.deployed("service-task"))
    val process = context.deployed("service-task")
    val handling = CountDownLatch(1)
    context.subscribe(TaskType.EXTERNAL, process.id) { task, _ ->
      handling.countDown()
      Thread.sleep(500)
      context.complete(task)
    }
    val worked = context.start(process)
    assertThat(handling.await(30, TimeUnit.SECONDS)).describedAs("the handler was called").isTrue()

    Thread.currentThread().interrupt()
    context.close()

    assertThat(Thread.interrupted()).isTrue()
    assertThat(SharedEngine.state(waiting)).isEqualTo(ProcessInstanceState.TERMINATED)
    // The handler that ran could finish.
    assertThat(SharedEngine.state(worked)).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  @Test
  fun `nothing of a test runs after its end`() {
    val before = threads()

    processTest {
      val process = deployed("service-task")
      subscribe(TaskType.EXTERNAL, process.id) { task, _ -> complete(task) }
      assertions().processIsFinished(start(process), emptyMap())
    }

    eventually { (threads() - before).isEmpty() }
  }

  private fun standsAt(instanceId: String, elementId: String) =
    SharedEngine.client.instance(instanceId.toLong())?.activeElementInstances.orEmpty().any { it.elementId == elementId && it.state == "TokenStateWaiting" }

  private fun running(engine: ZenBpmEngineContainer) = arrayOf("zenbpm.rest-address" to engine.restAddress, "zenbpm.grpc-address" to engine.grpcAddress)

  private fun withoutTestMode(test: (ZenBpmEngineContainer) -> Unit) = test(engineWithoutTestMode.value)

  /** The threads of clients, streams and deliveries. */
  private fun threads(): Set<Thread> = Thread.getAllStackTraces().keys.filterTo(mutableSetOf()) { thread -> listOf("zenbpm-", "HttpClient-", "grpc-").any { thread.name.startsWith(it) } }

  companion object {
    private val REST: String get() = ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")

    private val engineWithoutTestMode = lazy { ZenBpmEngineContainer().withEnv("CLUSTER_ENGINE_TEST_MODE", "false").apply { start() } }

    @JvmStatic
    @AfterAll
    fun stop() {
      if (engineWithoutTestMode.isInitialized()) engineWithoutTestMode.value.stop()
    }
  }
}
