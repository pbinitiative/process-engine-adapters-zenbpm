/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.springboot.lifecycle.ProcessApplicationLifecycleAutoConfiguration
import org.awaitility.Awaitility.await
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

/** The smallest configuration, as `name=value`. What a test gives after it counts. */
internal val REQUIRED_PROPERTIES = listOf("enabled=true", "service-tasks.delivery-strategy=SUBSCRIPTION", "user-tasks.delivery-strategy=SCHEDULED").map(::adapterProperty)

internal fun adapterProperty(property: String) = "${ZenBpmAdapterProperties.PREFIX}.$property"

// Not a value: an application of a test that lacks one of them reads the properties above.
private fun autoConfigurations(): Set<KClass<*>> = setOf(
  ZenBpmAdapterAutoConfiguration::class,
  ZenBpmClientAutoConfiguration::class,
  ProcessApplicationLifecycleAutoConfiguration::class,
  TaskExecutionAutoConfiguration::class,
  TaskSchedulingAutoConfiguration::class,
  JacksonAutoConfiguration::class,
  Jackson2AutoConfiguration::class,
)

/**
 * The auto-configurations of an application with the starter, in the order Spring Boot gives them. The lifecycle does not begin in such a context: it waits for
 * an event that only a [org.springframework.boot.SpringApplication] publishes.
 *
 * @param without what is not on the class path of the application
 */
internal fun starterContext(vararg properties: String, without: Set<KClass<*>> = emptySet()): ApplicationContextRunner = ApplicationContextRunner()
  .withConfiguration(AutoConfigurations.of(*(autoConfigurations() - without).map { it.java }.toTypedArray()))
  .withPropertyValues(*(REQUIRED_PROPERTIES + properties.map(::adapterProperty)).toTypedArray())

/** Waits with a deadline far above what is expected, so that a slow machine does not fail a test. */
internal fun eventually(condition: () -> Boolean) {
  await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(20)).until { condition() }
}

/** What the future fails with. AssertJ's `failsWithin` also holds for a future that is not done in time. */
internal fun CompletableFuture<*>.failure(within: Duration = Duration.ofSeconds(30)): Throwable =
  runCatching { get(within.toMillis(), TimeUnit.MILLISECONDS) }.exceptionOrNull().let { checkNotNull((it as? ExecutionException)?.cause) { "The future did not fail: $it" } }
