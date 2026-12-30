/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.VariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import

private val logger = KotlinLogging.logger {}

/** How the adapter reaches the engine. Every bean gives way to one of the application's own. */
@AutoConfiguration(
  // whose mappers the variables are written with
  afterName = [
    "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
    "org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration",
  ]
)
@ConditionalOnZenBpmAdapterEnabled
@EnableConfigurationProperties(ZenBpmAdapterProperties::class)
@Import(ZenBpmVariablesConfigurations.OfJackson3::class, ZenBpmVariablesConfigurations.OfJackson2::class, ZenBpmVariablesConfigurations.OfTheClient::class)
class ZenBpmClientAutoConfiguration {

  /** One bean, because the stream and the delivery have to have the same client id. */
  @Bean("zenbpm-client-configuration")
  @ConditionalOnMissingBean
  fun zenBpmClientConfiguration(properties: ZenBpmAdapterProperties): ZenBpmClientConfiguration = properties.engine.clientConfiguration()

  @Bean("zenbpm-rest-client")
  @ConditionalOnMissingBean
  fun zenBpmRestClient(configuration: ZenBpmClientConfiguration, variables: VariablesConverter): ZenBpmRestClient {
    // Its text has the names of the headers and none of their values.
    logger.info { "PROCESS-ENGINE-ZENBPM-400: The ZenBPM adapter is switched on with $configuration. Variables go through ${variables.javaClass.simpleName}." }
    return ZenBpmRestClient(configuration, variables)
  }

  /** It is opened by the delivery. */
  @Bean("zenbpm-job-stream")
  @ConditionalOnServiceTaskDeliveryStrategy(ServiceTaskDeliveryStrategy.SUBSCRIPTION)
  @ConditionalOnMissingBean
  fun zenBpmJobStream(configuration: ZenBpmClientConfiguration, variables: VariablesConverter): ZenBpmJobStream = ZenBpmJobStream(configuration, variables)
}
