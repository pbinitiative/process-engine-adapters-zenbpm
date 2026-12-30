/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.springboot.lifecycle.ProcessApplicationLifecycleAutoConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.context.annotation.Bean

/** The health of the engine, for an application with Spring Boot's health. `management.health.zenbpm.enabled=false` switches it off. */
@AutoConfiguration(after = [ZenBpmClientAutoConfiguration::class, ProcessApplicationLifecycleAutoConfiguration::class])
@ConditionalOnClass(HealthIndicator::class, ConditionalOnEnabledHealthIndicator::class)
@ConditionalOnZenBpmAdapterEnabled
@ConditionalOnEnabledHealthIndicator("zenbpm")
class ZenBpmHealthAutoConfiguration {

  /** Spring Boot calls the contributor `zenbpm`, after the bean. */
  @Bean
  @ConditionalOnMissingBean(name = ["zenbpmHealthIndicator"])
  fun zenbpmHealthIndicator(client: ZenBpmRestClient, stream: ObjectProvider<ZenBpmJobStream>, lifecycle: ProcessApplicationLifecycle): HealthIndicator =
    ZenBpmHealthIndicator(client, stream.ifAvailable, lifecycle)
}
