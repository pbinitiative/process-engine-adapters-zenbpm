/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleContext
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleParticipant
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskHandler
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.TaskType
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.support.GenericApplicationContext
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** An application as it is started in production: with everything Spring Boot finds on the class path, and with its events. The caller closes it. */
@EnableAutoConfiguration
internal class ApplicationOfTheTest {

  companion object {

    /** @param beans adds beans of the application, before the auto-configurations */
    fun start(vararg properties: String, engine: ZenBpmEngineContainer = ZenBpmEngineContainer.shared(), beans: GenericApplicationContext.() -> Unit = {}): ConfigurableApplicationContext {
      val addresses = listOf("engine.rest-address=${engine.restAddress}", "engine.grpc-address=${engine.grpcAddress}").map(::adapterProperty)
      // The last one counts, and a property that is given twice would be a list.
      val all = (REQUIRED_PROPERTIES + addresses + properties.map { if (it.startsWith("spring.")) it else adapterProperty(it) }).associate { it.substringBefore('=') to it.substringAfter('=') }
      return SpringApplicationBuilder(ApplicationOfTheTest::class.java)
        .web(WebApplicationType.NONE)
        .initializers({ (it as GenericApplicationContext).beans() })
        .run(*all.map { (name, value) -> "--$name=$value" }.toTypedArray())
    }
  }
}

/** The engine beside the application of the test. */
internal fun engineClient(engine: ZenBpmEngineContainer = ZenBpmEngineContainer.shared()) = ZenBpmRestClient(ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, "starter-it"))

/** A handler that keeps what it gets, and then does what the test wants. */
internal class Tasks(private val then: (TaskInformation) -> Unit = {}) : TaskHandler {

  val all: MutableList<TaskInformation> = CopyOnWriteArrayList()

  override fun accept(task: TaskInformation, payload: Map<String, Any?>) {
    all += task
    then(task)
  }

  fun await(): TaskInformation {
    eventually { all.isNotEmpty() }
    return all.first()
  }
}

internal fun TaskSubscriptionApi.subscribe(type: TaskType, description: String?, handler: TaskHandler) {
  subscribeForTask(SubscribeForTaskCmd(emptyMap(), type, description, null, handler, { })).get()
}

/** Does something at a phase of the lifecycle. */
internal fun ProcessApplicationLifecycle.at(phase: Int, act: (ProcessApplicationLifecycleContext) -> Unit) = register(object : ProcessApplicationLifecycleParticipant {
  override fun getPhase() = phase
  override fun onPhase(context: ProcessApplicationLifecycleContext) = act(context)
})

/** The names of the threads the adapter has at this moment. Those of the gRPC library and the JDK's HTTP client end a while after their owner. */
internal fun threadsOfTheAdapter() = Thread.getAllStackTraces().keys.map { it.name }.filter { it.startsWith("zenbpm-") }

/** A thread ends a moment after it was told to, so right after a stop it may still be there. */
internal fun assertThatNoThreadOfTheAdapterIsLeft(): Unit =
  await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(20)).untilAsserted { assertThat(threadsOfTheAdapter()).isEmpty() }
