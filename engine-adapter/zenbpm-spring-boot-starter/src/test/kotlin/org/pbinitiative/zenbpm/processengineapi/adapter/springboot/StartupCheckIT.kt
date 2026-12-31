/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.deploy.NamedResource
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.boot.availability.ApplicationAvailability
import org.springframework.boot.availability.LivenessState
import org.springframework.boot.availability.ReadinessState
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.ApplicationContext
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.support.GenericApplicationContext
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import kotlin.concurrent.thread

/** The start of an application whose engine is not there yet, or not at all. */
@ExtendWith(OutputCaptureExtension::class)
internal class StartupCheckIT {

  private val engine = ZenBpmEngineContainer.shared().restAddress.removePrefix("http://")

  private fun starting(vararg properties: String, beans: GenericApplicationContext.() -> Unit = {}): CompletableFuture<ConfigurableApplicationContext> {
    val outcome = CompletableFuture<ConfigurableApplicationContext>()
    thread {
      runCatching { ApplicationOfTheTest.start("user-tasks.delivery-strategy=DISABLED", *properties, beans = beans) }.fold(outcome::complete, outcome::completeExceptionally)
    }
    return outcome
  }

  /** The application registered its deployment before the adapter registered its wait. */
  @Test
  fun `an application that deploys at INFRASTRUCTURE_READY starts together with its engine`(output: CapturedOutput) {
    val process = TestModel.bpmn("service-task")
    TcpRelay.to(engine).use { relay ->
      relay.cut()
      val application = starting("engine.rest-address=http://${relay.address}", "engine.command-retry-time=0s") {
        registerBean(SmartInitializingSingleton::class.java, Supplier {
          getBean(ProcessApplicationLifecycle::class.java).at(ProcessApplicationPhase.INFRASTRUCTURE_READY) {
            getBean(DeploymentApi::class.java).deploy(DeployBundleCommand(listOf(NamedResource("${process.id}.bpmn", process.content.inputStream())))).get()
          }
          SmartInitializingSingleton { }
        })
      }
      eventually { "PROCESS-ENGINE-ZENBPM-012" in output.all }
      Thread.sleep(2500)
      assertThat(application).isNotDone()
      relay.restoreTo(engine)

      application.get(60, TimeUnit.SECONDS).use {
        engineClient().use { client ->
          assertThat(client.processDefinitions(process.id).items).hasSize(1)
          assertThat(output.all.lines().single { line -> "PROCESS-ENGINE-ZENBPM-014" in line }).contains("commit ${client.status().commit}")
        }
        assertThat(output.all).doesNotContain("PROCESS-ENGINE-ZENBPM-015")
      }
    }
  }

  /** Why a pod needs a startup probe: a liveness probe asks for the first of the two. */
  @Test
  fun `the application is neither live nor ready while it waits`(output: CapturedOutput) {
    TcpRelay.to(engine).use { relay ->
      relay.cut()
      val context = CompletableFuture<ApplicationContext>()
      val application = starting("engine.rest-address=http://${relay.address}") { context.complete(this) }
      eventually { "PROCESS-ENGINE-ZENBPM-012" in output.all }

      val availability = context.get().getBean(ApplicationAvailability::class.java)
      assertThat(availability.livenessState).isEqualTo(LivenessState.BROKEN)
      assertThat(availability.readinessState).isEqualTo(ReadinessState.REFUSING_TRAFFIC)
      relay.restoreTo(engine)

      application.get(60, TimeUnit.SECONDS).use {
        assertThat(availability.livenessState).isEqualTo(LivenessState.CORRECT)
        assertThat(availability.readinessState).isEqualTo(ReadinessState.ACCEPTING_TRAFFIC)
      }
    }
  }

  @Test
  fun `without an engine the start fails and says what to look at`(output: CapturedOutput) {
    val failure = starting("engine.rest-address=http://localhost:1", "engine.startup-wait=0s").failure()

    assertThat(failure).hasMessageContaining("http://localhost:1")
    assertThat(output.all.substringAfter("APPLICATION FAILED TO START"))
      .contains("http://localhost:1", "'${adapterProperty("engine.rest-address")}'", "'${adapterProperty("engine.startup-wait")}'")
    assertThatNoThreadOfTheAdapterIsLeft()
  }

  /** The start is on a thread of its own here. Nobody else would end it before its time is over. */
  @ParameterizedTest
  @ValueSource(longs = [0, 300])
  fun `an application can be closed while it waits, while it asks as well as between two questions`(later: Long, output: CapturedOutput) {
    val context = CompletableFuture<ConfigurableApplicationContext>()
    val application = starting("engine.rest-address=http://localhost:1", "engine.startup-wait=1h") { context.complete(this) }
    eventually { "PROCESS-ENGINE-ZENBPM-012" in output.all }

    Thread.sleep(later)
    val closing = thread { context.get().close() }

    closing.join(TimeUnit.SECONDS.toMillis(30))
    assertThat(closing.isAlive).isFalse()
    assertThat(application.failure()).hasStackTraceContaining("because the application ends")
    assertThatNoThreadOfTheAdapterIsLeft()
  }

  @Test
  fun `the engine is waited for with lazy initialisation as well`(output: CapturedOutput) {
    starting("spring.main.lazy-initialization=true").get(60, TimeUnit.SECONDS).close()

    assertThat(output.all).contains("PROCESS-ENGINE-ZENBPM-014")
  }
}
