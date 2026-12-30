/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.correlation.CorrelationApi
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import dev.bpmcrafters.processengineapi.task.CompleteTaskByErrorCmd
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.task.FailTaskCmd
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Duration
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

@Timeout(60)
internal class SettlingApisTest {

  // An engine whose only instance is at work until a test says otherwise. The instance 42 and the job 7 in it are all it knows.
  @Volatile
  private var isBusy = false
  private val engine = FakeEngine {
    it.answer(200, when (it.requestURI.path) {
      "/v1/process-instances/42" -> """{"key": 42, "processDefinitionKey": 2, "version": 1, "createdAt": "2026-12-30T15:14:12Z", "state": "active", "processType": "default", "variables": {},
        "activeElementInstances": [{"elementInstanceKey": 3, "elementId": "e", "state": "TokenState${if (isBusy) "Running" else "Waiting"}", "createdAt": "2026-12-30T15:14:12Z"}]}"""
      "/v1/jobs/7" -> """{"key": 7, "type": "t", "state": "completed", "elementId": "e", "elementType": "SERVICE_TASK", "elementInstanceKey": 9, "processInstanceKey": 42, "createdAt": "2026-12-30T15:14:12Z", "inputVariables": {}}"""
      else -> """{"partitions": [], "count": 0, "page": 1, "size": 100, "totalCount": 0}"""
    })
  }
  private val client = ZenBpmRestClient(ZenBpmClientConfiguration(engine.address, "localhost:1", "settling"))
  private val rest = EngineAtRest(InstanceReader(EngineCommands(client, ZenBpmCommandRetry(), Runnable::run).calls), Duration.ofSeconds(30))

  private val start = CompletableFuture<ProcessInformation>()
  private val done = CompletableFuture<Empty>()
  private val started = StartedInstances()

  private val starts = SettlingStartProcessApi(object : StartProcessApi {
    override fun startProcess(cmd: StartProcessCommand) = start
    override fun getSupportedRestrictions() = setOf("businessKey")
    override fun meta(instance: MetaInfoAware) = object : MetaInfo {}
  }, started, rest)
  private val userTasks = SettlingUserTaskCompletionApi(object : UserTaskCompletionApi {
    override fun completeTask(cmd: CompleteTaskCmd) = done
    override fun completeTaskByError(cmd: CompleteTaskByErrorCmd) = done
  }, rest)
  private val serviceTasks = SettlingServiceTaskCompletionApi(object : ServiceTaskCompletionApi {
    override fun completeTask(cmd: CompleteTaskCmd) = done
    override fun completeTaskByError(cmd: CompleteTaskByErrorCmd) = done
    override fun failTask(cmd: FailTaskCmd) = done
  }, rest)
  private val messages = SettlingCorrelationApi(object : CorrelationApi {
    override fun correlateMessage(cmd: CorrelateMessageCmd) = done
    override fun getSupportedRestrictions() = setOf("messageTTL")
    override fun meta(instance: MetaInfoAware) = object : MetaInfo {}
  }, started, rest)

  /** All but the start. */
  private val operations: Map<String, () -> CompletableFuture<Empty>> = mapOf(
    "user task" to { userTasks.completeTask(CompleteTaskCmd("7", emptyMap())) },
    "user task, error" to { userTasks.completeTaskByError(CompleteTaskByErrorCmd("7", "code", null, emptyMap())) },
    "service task" to { serviceTasks.completeTask(CompleteTaskCmd("7", emptyMap())) },
    "service task, error" to { serviceTasks.completeTaskByError(CompleteTaskByErrorCmd("7", "code", null, emptyMap())) },
    "service task, failure" to { serviceTasks.failTask(FailTaskCmd("7", "no", null, 0, null)) },
    "message" to { messages.correlateMessage(CorrelateMessageCmd("m", emptyMap<String, Any>(), Correlation.withKey("o"))) },
  )

  @AfterEach
  fun close() {
    client.close()
    engine.close()
  }

  @Test
  fun `the future of a start is done when the instance rests, and the instance is remembered before that`() {
    isBusy = true
    val future = start()

    val worker = thread { start.complete(ProcessInformation("42", emptyMap())) }

    awaitLooks()
    assertThat(started.all).containsExactly(42L)
    assertThat(future).isNotDone()
    isBusy = false
    assertThat(future.get().instanceId).isEqualTo("42")
    worker.join()
  }

  @Test
  fun `the instance is remembered before the caller knows it`() {
    val future = start()
    // It runs before the actions added earlier. If the adapter had added its own to this future, it would come too late.
    val knownThen = future.thenApply { started.all }

    start.complete(ProcessInformation("42", emptyMap()))

    assertThat(knownThen.get()).containsExactly(42L)
  }

  @Test
  fun `the future of whatever moves an instance is done when that rests`() {
    started.remember(ProcessInformation("42", emptyMap()))
    done.complete(Empty)

    operations.forEach { (name, operation) ->
      isBusy = true
      engine.requests.clear()
      val future = CompletableFuture.supplyAsync { operation() }.thenCompose { it }

      awaitLooks()
      assertThat(future).describedAs(name).isNotDone()
      isBusy = false
      assertThat(future.get()).describedAs(name).isEqualTo(Empty)
    }
  }

  @Test
  fun `what fails does so at once and with its own exception, for every way to ask`() {
    isBusy = true
    val failure = IllegalStateException("no")
    val futures = operations.mapValues { it.value() } + ("start" to start())

    done.completeExceptionally(failure)
    start.completeExceptionally(failure)

    futures.forEach { (name, future) -> assertThat(future.handle { _, e -> e }.get()).describedAs(name).isSameAs(failure) }
    assertThat(started.all).isEmpty()
    assertThat(engine.requests).isEmpty()
  }

  @Test
  fun `an instance whose start nobody waits for any more is remembered as well`() {
    start().cancel(true)

    start.complete(ProcessInformation("42", emptyMap()))

    assertThat(started.all).containsExactly(42L)
  }

  @Test
  fun `anything else that is cancelled is cancelled in the adapter too`() {
    // The adapter publishes a message again for as long as its own future is not done.
    operations.getValue("message")().cancel(true)

    assertThat(done).isCancelled()
  }

  @Test
  fun `everything else is that of the adapter`() {
    assertThat(starts.getSupportedRestrictions()).containsExactly("businessKey")
    assertThat(messages.getSupportedRestrictions()).containsExactly("messageTTL")
  }

  private fun start() = starts.startProcess(StartProcessByDefinitionCmd("process", emptyMap()))

  /** Until it has looked twice and gone on waiting. */
  private fun awaitLooks() = eventually { engine.requests.count { it.first == "/v1/process-instances/42" } > 2 }
}
