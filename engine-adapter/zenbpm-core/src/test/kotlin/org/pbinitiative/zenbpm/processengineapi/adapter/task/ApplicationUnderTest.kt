/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskHandler
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskSubscription
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskTerminationHandler
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.task.UnsubscribeFromTaskCmd
import org.awaitility.Awaitility.await
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One application instance with the delivery of service tasks, on an engine of the test.
 *
 * @param engine the engine, and the commands of this application instance
 * @param grpcAddress where the stream finds the engine, for a test with a relay in between
 */
internal class ApplicationUnderTest(
  private val engine: EngineUnderTest,
  configuration: ServiceTaskDeliveryConfiguration = ServiceTaskDeliveryConfiguration(),
  grpcAddress: String = ZenBpmEngineContainer.shared().grpcAddress,
) : AutoCloseable {

  val clientId = "${UUID.randomUUID()}"
  val repository = ConcurrentSubscriptionRepository()
  val openDeliveries = OpenDeliveries()
  val stream = ZenBpmJobStream(ZenBpmClientConfiguration("http://localhost:1", grpcAddress, clientId))
  val delivery = SubscribingServiceTaskDelivery(stream, engine.commands.calls, clientId, repository, openDeliveries, configuration)
  val completion: ServiceTaskCompletionApi = ZenBpmServiceTaskCompletionApiImpl(engine.commands, openDeliveries)
  val subscriptions: TaskSubscriptionApi = ZenBpmTaskSubscriptionApiImpl(repository, listOf(delivery))

  fun subscribe(jobType: String, tasks: Tasks, restrictions: Map<String, String> = emptyMap(), payload: Set<String>? = null): TaskSubscription =
    subscriptions.subscribeForTask(SubscribeForTaskCmd(restrictions, TaskType.EXTERNAL, jobType, payload, tasks, tasks.terminations)).get()

  fun unsubscribe(subscription: TaskSubscription) {
    subscriptions.unsubscribe(UnsubscribeFromTaskCmd(subscription)).get()
  }

  fun start() = apply { delivery.start() }

  override fun close() = delivery.close()
}

/** A task as a handler got it. */
internal class HandledTask(val information: TaskInformation, val payload: Map<String, Any?>, val at: Instant = Instant.now()) {
  val taskId get() = information.taskId
  val instance get() = information.meta["processInstanceId"]
}

/** A handler that keeps what it gets, and then does what the test wants. */
internal class Tasks(private val then: (HandledTask) -> Unit = {}) : TaskHandler {

  val all: MutableList<HandledTask> = CopyOnWriteArrayList()
  val ended: MutableList<TaskInformation> = CopyOnWriteArrayList()
  val terminations = TaskTerminationHandler { ended += it }

  override fun accept(task: TaskInformation, payload: Map<String, Any?>) {
    val handled = HandledTask(task, payload)
    all += handled
    then(handled)
  }

  fun await(number: Int = 1): HandledTask {
    eventually { all.size >= number }
    return all[number - 1]
  }

  /** Waits for the [number]th end of a task. */
  fun awaitEnd(number: Int = 1): TaskInformation {
    eventually { ended.size >= number }
    return ended[number - 1]
  }
}

/** A payload supplier that throws, and keeps on which threads it was asked. */
internal class FailingSupplier : PayloadSupplier {

  val thrown = IllegalStateException("out of stock")
  val askedOn: MutableList<Thread> = CopyOnWriteArrayList()

  override fun get(): Map<String, Any?> {
    askedOn += Thread.currentThread()
    throw thrown
  }
}

internal val TaskInformation.reason get() = meta[TaskInformation.REASON]

/** Waits with a deadline far above what is expected, so that a slow machine does not fail a test. */
internal fun eventually(condition: () -> Boolean) {
  await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(20)).until { condition() }
}

/** A value the engine takes and Jackson does not read. */
internal val TOO_DEEP = "{\"a\":".repeat(1_100) + "1" + "}".repeat(1_100)
