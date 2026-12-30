/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import com.fasterxml.jackson.databind.ObjectMapper
import org.pbinitiative.zenbpm.processengineapi.adapter.client.JacksonVariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.VariablesConverter
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.json.JsonMapper

/**
 * With which mapper the variables are written and read, see decision 31 in the repository's DECISIONS.md. The first of these that applies counts, in the order in which
 * [ZenBpmClientAutoConfiguration] imports them, and a [VariablesConverter] of the application comes before all.
 */
internal object ZenBpmVariablesConfigurations {

  private const val CONVERTER = "zenbpm-variables-converter"

  /** A [JsonMapper] and not any mapper of Jackson 3: one for YAML would write no JSON. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(JsonMapper::class)
  @ConditionalOnSingleCandidate(JsonMapper::class)
  @ConditionalOnMissingBean(VariablesConverter::class)
  class OfJackson3 {

    @Bean(CONVERTER)
    fun variablesConverter(mapper: JsonMapper): VariablesConverter = Jackson3VariablesConverter(mapper)
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnSingleCandidate(ObjectMapper::class)
  @ConditionalOnMissingBean(VariablesConverter::class)
  class OfJackson2 {

    @Bean(CONVERTER)
    fun variablesConverter(mapper: ObjectMapper): VariablesConverter = JacksonVariablesConverter(mapper)
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnMissingBean(VariablesConverter::class)
  class OfTheClient {

    @Bean(CONVERTER)
    fun variablesConverter(): VariablesConverter = JacksonVariablesConverter()
  }
}
