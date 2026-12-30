/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.pbinitiative.zenbpm.processengineapi.adapter.task.UserTaskDeliveryStrategy
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

class ZenBpmAdapterConditionsTest {

  /** As an application that brings a delivery of its own with one strategy. */
  @Configuration(proxyBeanMethods = false)
  private class ForEachStrategy {

    @Bean
    @ConditionalOnServiceTaskDeliveryStrategy(ServiceTaskDeliveryStrategy.SUBSCRIPTION)
    fun serviceSubscription() = Any()

    @Bean
    @ConditionalOnServiceTaskDeliveryStrategy(ServiceTaskDeliveryStrategy.CUSTOM)
    fun serviceCustom() = Any()

    @Bean
    @ConditionalOnUserTaskDeliveryStrategy(UserTaskDeliveryStrategy.SCHEDULED)
    fun userScheduled() = Any()

    @Bean
    @ConditionalOnUserTaskDeliveryStrategy(UserTaskDeliveryStrategy.CUSTOM)
    fun userCustom() = Any()

    @Bean
    @ConditionalOnUserTaskDeliveryStrategy(UserTaskDeliveryStrategy.DISABLED)
    fun userDisabled() = Any()
  }

  @ParameterizedTest
  @CsvSource(
    "true, SUBSCRIPTION, SCHEDULED, serviceSubscription userScheduled",
    "true, custom, disabled, serviceCustom userDisabled",
    // every spelling the property itself accepts
    "true, Sub_Scription, Custom, serviceSubscription userCustom",
    "true, PUSH, , ''",
    "false, SUBSCRIPTION, SCHEDULED, ''",
    ", SUBSCRIPTION, SCHEDULED, ''",
  )
  fun `a bean is made for the strategy it names, and only with the adapter switched on`(enabled: String?, service: String?, user: String?, beans: String) {
    val properties = mapOf("enabled" to enabled, "service-tasks.delivery-strategy" to service, "user-tasks.delivery-strategy" to user)
      .filterValues { it != null }.map { (name, value) -> "${ZenBpmAdapterProperties.PREFIX}.$name=$value" }

    ApplicationContextRunner().withUserConfiguration(ForEachStrategy::class.java).withPropertyValues(*properties.toTypedArray()).run {
      assertThat(it.getBeanNamesForType(Any::class.java).filter { name -> name.startsWith("service") || name.startsWith("user") })
        .containsExactlyInAnyOrderElementsOf(beans.split(" ").filter(String::isNotEmpty))
    }
  }
}
