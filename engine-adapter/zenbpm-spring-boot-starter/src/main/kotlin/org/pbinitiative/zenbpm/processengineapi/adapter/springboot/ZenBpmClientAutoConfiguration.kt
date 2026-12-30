/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean

/** How the adapter reaches the engine. */
@AutoConfiguration
@ConditionalOnZenBpmAdapterEnabled
@EnableConfigurationProperties(ZenBpmAdapterProperties::class)
class ZenBpmClientAutoConfiguration {

  /** One bean, because the stream and the delivery have to have the same client id. */
  @Bean("zenbpm-client-configuration")
  @ConditionalOnMissingBean
  fun zenBpmClientConfiguration(properties: ZenBpmAdapterProperties): ZenBpmClientConfiguration = properties.engine.clientConfiguration()
}
