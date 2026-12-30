/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskSubscription
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.task.UnsubscribeFromTaskCmd
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** The delivery with a mocked client and a mocked stream, for what an engine does not do when a test wants it to. The test pushes the jobs. */
internal class DeliveryUnderTest(configuration: ServiceTaskDeliveryConfiguration = ServiceTaskDeliveryConfiguration()) : AutoCloseable {

  private lateinit var listener: (WaitingJobRef) -> Unit
  private val executor = Executors.newVirtualThreadPerTaskExecutor()

  /** What the stream was told, as `subscribe <type> <lock time> <cap>` and so on. */
  val told: MutableList<String> = CopyOnWriteArrayList()

  /** The failures the engine was told of, by job key. */
  val failures: MutableList<Pair<Long, JobFailure>> = CopyOnWriteArrayList()

  val client = mock<ZenBpmRestClient> {
    on { instance(any()) } doAnswer { instanceRef(it.getArgument(0)) }
    on { failJob(any(), any()) } doAnswer { failures += it.getArgument<Long>(0) to it.getArgument(1) }
  }

  /** What the stream says of itself. */
  @Volatile
  var streamState: JobStreamState = JobStreamState.Connected

  val stream = mock<ZenBpmJobStream> {
    on { state } doAnswer { streamState }
    on { open(any()) } doAnswer { listener = it.getArgument(0) }
    on { subscribe(any(), any(), any()) } doAnswer { told += "subscribe ${it.arguments.joinToString(" ")}" }
    on { unsubscribe(any()) } doAnswer { told += "unsubscribe ${it.arguments.single()}" }
    on { close() } doAnswer { told += "close" }
  }
  val commands = EngineCommands(client, ZenBpmCommandRetry(Duration.ofMillis(300)), executor)
  val repository = ConcurrentSubscriptionRepository()
  val openDeliveries = OpenDeliveries()
  val delivery = SubscribingServiceTaskDelivery(stream, commands.calls, CLIENT_ID, repository, openDeliveries, configuration)
  val completion = ZenBpmServiceTaskCompletionApiImpl(commands, openDeliveries)
  private val api = ZenBpmTaskSubscriptionApiImpl(repository, listOf(delivery))

  fun start() = apply { delivery.start() }

  fun subscribe(tasks: Tasks, restrictions: Map<String, String> = emptyMap(), jobType: String = JOB_TYPE, payload: Set<String>? = null): TaskSubscription =
    api.subscribeForTask(SubscribeForTaskCmd(restrictions, TaskType.EXTERNAL, jobType, payload, tasks, tasks.terminations)).get()

  fun unsubscribe(subscription: TaskSubscription) {
    api.unsubscribe(UnsubscribeFromTaskCmd(subscription)).get()
  }

  fun push(job: WaitingJobRef) = listener(job)

  /** Awaits the [number]th failure the engine was told of. */
  fun awaitFailure(number: Int = 1): JobFailure {
    eventually { failures.size >= number }
    return failures[number - 1].second
  }

  override fun close() {
    delivery.close()
    executor.shutdownNow()
  }

  companion object {
    const val JOB_TYPE = "charge"
    const val CLIENT_ID = "client"
    const val INSTANCE = 77L

    fun job(
      key: Long,
      attempt: Int = 1,
      token: Long? = 1,
      type: String = JOB_TYPE,
      elementId: String = "task",
      elementType: String = "SERVICE_TASK",
      listenerEventType: String? = null,
      instance: Long = INSTANCE,
      retries: Int = 3,
      receivedAt: Instant = Instant.now(),
      lockUntil: Instant = receivedAt.plusSeconds(300),
      variables: () -> Map<String, Any?> = { mapOf("a" to 1, "b" to 2) },
    ) = WaitingJobRef(
      key, type, instance, elementId, elementType, listenerEventType, mapOf("url" to "https://example.com"), Instant.parse("2026-12-29T10:00:00Z"), retries, attempt, token,
      lockUntil, receivedAt, variables,
    )

    fun instanceRef(key: Long, type: ProcessType = ProcessType.DEFAULT, parent: Long? = null) = ProcessInstanceRef(
      key, processDefinitionKey = 5, bpmnProcessId = "process", version = 1, createdAt = Instant.EPOCH, state = ProcessInstanceState.ACTIVE, processType = type,
      parentProcessInstanceKey = parent, variables = emptyMap(),
    )

    fun jobRef(key: Long, state: JobState = JobState.ACTIVE) =
      JobRef(key, JOB_TYPE, state, "task", "SERVICE_TASK", elementInstanceKey = 9, processInstanceKey = INSTANCE, createdAt = Instant.EPOCH, inputVariables = emptyMap())

    fun gone(status: Int = 409) = ZenBpmException.Gone("answered $status", "POST", "/v1/jobs/1/fail", status)

    fun unavailable() = ZenBpmException.Unavailable("got no answer", "POST", "/v1/jobs/1/fail", null)
  }
}
