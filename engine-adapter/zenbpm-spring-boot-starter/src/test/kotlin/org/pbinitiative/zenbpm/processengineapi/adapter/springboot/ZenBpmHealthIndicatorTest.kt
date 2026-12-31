/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.boot.health.contributor.Status

/** What the health says about an answer, and when there is one. */
class ZenBpmHealthIndicatorTest {

  private fun starter(vararg properties: String) = starterContext(*properties).withConfiguration(AutoConfigurations.of(ZenBpmHealthAutoConfiguration::class.java))

  private fun health(engine: LocalEngine, vararg properties: String): Health {
    lateinit var health: Health
    starter("engine.rest-address=${engine.address}", *properties).run { health = checkNotNull(it.getBean(HealthIndicator::class.java).health(true)) }
    return health
  }

  @Test
  fun `an engine without a leader is down, and its reasons are details`() {
    LocalEngine(503, """{"status":"down","reasons":["no leader"]}""").use { engine ->
      val health = health(engine)

      assertThat(health.status).isEqualTo(Status.DOWN)
      assertThat(health.details).containsEntry("reasons", listOf("no leader")).containsEntry("jobStream", "not opened").containsEntry("lifecycle", "NOT_STARTED")
    }
  }

  @Test
  fun `an answer that is none of the engine's is down, and one question is one request`() {
    LocalEngine(404).use { engine ->
      val health = health(engine)

      assertThat(health.status).isEqualTo(Status.DOWN)
      assertThat(health.details).containsKeys("error", "jobStream", "lifecycle")
      assertThat(engine.requests).hasSize(1)
    }
  }

  @Test
  fun `without a job stream there is no word about one`() {
    LocalEngine(200).use { engine ->
      assertThat(health(engine, "service-tasks.delivery-strategy=CUSTOM").details).containsOnlyKeys("lifecycle")
    }
  }

  /** By its name, since an application has more than one of the type. */
  @Test
  fun `one of the application's own takes its place under the same name only`() {
    val own = HealthIndicator { Health.up().build() }

    starter().withBean("zenbpmHealthIndicator", HealthIndicator::class.java, { own }).run { assertThat(it.getBean(HealthIndicator::class.java)).isSameAs(own) }
    starter().withBean("another", HealthIndicator::class.java, { own }).run { assertThat(it.getBeansOfType(HealthIndicator::class.java)).containsOnlyKeys("another", "zenbpmHealthIndicator") }
  }

  @ParameterizedTest
  @ValueSource(strings = ["management.health.zenbpm.enabled=false", "management.health.defaults.enabled=false", "${ZenBpmAdapterProperties.PREFIX}.enabled=false"])
  fun `it can be switched off as every other one, and is off with the adapter`(property: String) {
    starter().withPropertyValues(property).run { assertThat(it).hasNotFailed().doesNotHaveBean(HealthIndicator::class.java) }
  }
}
