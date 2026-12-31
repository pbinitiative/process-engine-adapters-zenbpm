/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.task.UserTaskDeliveryStrategy
import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.core.env.SystemEnvironmentPropertySource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.UnknownHostException
import java.time.Duration
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

@ExtendWith(OutputCaptureExtension::class)
class ZenBpmAdapterPropertiesTest {

  private val context = ApplicationContextRunner().withUserConfiguration(ClientOnly::class.java)

  @ImportAutoConfiguration(ZenBpmClientAutoConfiguration::class)
  private class ClientOnly

  @ParameterizedTest
  @ValueSource(strings = ["", "false"])
  fun `without the property enabled there is no bean of the adapter`(enabled: String) {
    val properties = REQUIRED.filter { "enabled" !in it } + if (enabled.isEmpty()) emptyList() else listOf("$PREFIX.enabled=$enabled")

    context.withPropertyValues(*properties.toTypedArray()).run {
      assertThat(it).hasNotFailed()
      assertThat(it.beanDefinitionNames.filter { name -> "zenbpm" in name.lowercase() && !name.endsWith("ClientOnly") }).isEmpty()
    }
  }

  @Test
  fun `the smallest configuration has the documented defaults`() {
    context.withPropertyValues(*REQUIRED).run {
      val properties = it.getBean(ZenBpmAdapterProperties::class.java)

      assertThat(properties.engine.restAddress).isEqualTo("http://localhost:8080")
      assertThat(properties.serviceTasks.deliveryStrategy).isEqualTo(ServiceTaskDeliveryStrategy.SUBSCRIPTION)
      assertThat(properties.serviceTasks.deliveryConfiguration().lockTime).isEqualTo(Duration.ofMinutes(5))
      assertThat(properties.userTasks.deliveryStrategy).isEqualTo(UserTaskDeliveryStrategy.SCHEDULED)
      assertThat(properties.userTasks.jobTypes).containsExactly("user-task-type")
    }
  }

  @Test
  fun `every property arrives where it is used`() {
    context.withPropertyValues(
      "$PREFIX.enabled=true",
      "$PREFIX.engine.rest-address=https://proxy/zenbpm/", "$PREFIX.engine.grpc-address=proxy:443", "$PREFIX.engine.grpc-plaintext=false", "$PREFIX.engine.client-id=me",
      "$PREFIX.engine.request-timeout=3s", "$PREFIX.engine.command-retry-time=4s", "$PREFIX.engine.startup-wait=0s", "$PREFIX.engine.headers.X-Api-Key=abcde",
      "$PREFIX.service-tasks.delivery-strategy=custom", "$PREFIX.service-tasks.max-active-jobs=1", "$PREFIX.service-tasks.handler-threads=2",
      "$PREFIX.service-tasks.lock-time-in-seconds=3", "$PREFIX.service-tasks.max-lock-time=4m", "$PREFIX.service-tasks.retry-timeout-in-seconds=5",
      "$PREFIX.service-tasks.unmatched-max-backoff=6s", "$PREFIX.service-tasks.shutdown-grace=7s",
      "$PREFIX.user-tasks.delivery-strategy=disabled", "$PREFIX.user-tasks.schedule-delivery-fixed-rate-in-seconds=8", "$PREFIX.user-tasks.job-types=a,b",
      "$PREFIX.correlation.retry-window=9s",
    ).run {
      val properties = it.getBean(ZenBpmAdapterProperties::class.java)
      with(it.getBean(ZenBpmClientConfiguration::class.java)) {
        assertThat(listOf(restAddress, grpcAddress, grpcPlaintext, clientId, requestTimeout, headers))
          .containsExactly("https://proxy/zenbpm", "proxy:443", false, "me", Duration.ofSeconds(3), mapOf("X-Api-Key" to "abcde"))
      }
      assertThat(properties.engine.commandRetryTime).isEqualTo(Duration.ofSeconds(4))
      assertThat(properties.engine.startupWait).isZero()
      with(properties.serviceTasks.deliveryConfiguration()) {
        assertThat(listOf(maxActiveJobs, handlerThreads)).containsExactly(1, 2)
        assertThat(listOf(lockTime, maxLockTime, retryTimeout, unmatchedMaxBackoff, shutdownGrace))
          .containsExactly(Duration.ofSeconds(3), Duration.ofMinutes(4), Duration.ofSeconds(5), Duration.ofSeconds(6), Duration.ofSeconds(7))
      }
      assertThat(properties.userTasks.timeBetweenLooks).isEqualTo(Duration.ofSeconds(8))
      assertThat(properties.userTasks.jobTypes).containsExactly("a", "b")
      assertThat(properties.correlation.retryWindow).isEqualTo(Duration.ofSeconds(9))
    }
  }

  /** As everywhere in Spring Boot. Whoever takes the number for seconds gets a timeout of ten milliseconds. */
  @ParameterizedTest
  @CsvSource("10s, 10000", "PT10S, 10000", "10, 10")
  fun `a duration without a unit is one of milliseconds`(value: String, milliseconds: Long) {
    context.withPropertyValues(*REQUIRED, "$PREFIX.engine.request-timeout=$value").run {
      assertThat(it.getBean(ZenBpmAdapterProperties::class.java).engine.requestTimeout).isEqualTo(Duration.ofMillis(milliseconds))
    }
  }

  @Test
  fun `the properties can come from environment variables`() {
    context.withInitializer {
      it.environment.propertySources.addFirst(
        SystemEnvironmentPropertySource(
          "test-systemEnvironment",
          mapOf(
            "${VARIABLE}_ENABLED" to "true",
            "${VARIABLE}_SERVICETASKS_DELIVERYSTRATEGY" to "SUBSCRIPTION",
            "${VARIABLE}_USERTASKS_DELIVERYSTRATEGY" to "scheduled",
            "${VARIABLE}_ENGINE_HEADERS_XAPIKEY" to "abcde",
          )
        )
      )
    }.run {
      val properties = it.getBean(ZenBpmAdapterProperties::class.java)
      assertThat(properties.serviceTasks.deliveryStrategy).isEqualTo(ServiceTaskDeliveryStrategy.SUBSCRIPTION)
      assertThat(properties.userTasks.deliveryStrategy).isEqualTo(UserTaskDeliveryStrategy.SCHEDULED)
      // Why the documentation says to write the names of headers into a file.
      assertThat(properties.engine.headers).containsOnlyKeys("xapikey")
    }
  }

  @ParameterizedTest
  @CsvSource(
    "service-tasks, SUBSCRIPTION or CUSTOM",
    "user-tasks, SCHEDULED or CUSTOM or DISABLED",
  )
  fun `a start without a delivery strategy fails and names the property and its values`(group: String, values: String, output: CapturedOutput) {
    // Without the whole group, and with a group that lacks it.
    for (other in listOf("engine.client-id=me", if (group == "service-tasks") "service-tasks.handler-threads=2" else "user-tasks.job-types=a")) {
      val before = output.all.length

      failingStart(*REQUIRED.filter { ".$group." !in it }.toTypedArray(), "$PREFIX.$other")

      assertThat(output.all.substring(before))
        .contains("APPLICATION FAILED TO START", "because of the property '$PREFIX.$group.delivery-strategy'.", "It is required, and it is not set.", "Set it to $values.")
        .doesNotContain("NullPointerException")
    }
  }

  @Test
  fun `a strategy that does not exist is reported with its origin and the values there are`(output: CapturedOutput) {
    failingStart(*REQUIRED.filter { ".service-tasks." !in it }.toTypedArray(), "$PREFIX.service-tasks.delivery-strategy=PUSH")

    assertThat(output.all).contains("Property: $PREFIX.service-tasks.delivery-strategy", "Value: \"PUSH\"", "Origin: ", "The following values are valid:", "CUSTOM", "SUBSCRIPTION")
  }

  @ParameterizedTest
  @CsvSource(
    delimiter = '|',
    value = [
      "engine.rest-address|localhost:8080|is not of the form http://host:port",
      "engine.rest-address|http://localhost:8080/v1|must not end with /v1",
      "engine.grpc-address|http://localhost:9090|is not of the form host:port",
      "engine.client-id|jürgen|printable ASCII",
      "engine.request-timeout|0s|is not positive",
      "engine.command-retry-time|-1s|is negative",
      "engine.startup-wait|-1s|is negative",
      "engine.startup-wait|400d|longer than 365 days",
      "service-tasks.max-active-jobs|0|no service task would arrive",
      "service-tasks.handler-threads|-1|at least one handler thread",
      "service-tasks.lock-time-in-seconds|-5|The lock time PT-5S is not positive.",
      "service-tasks.max-lock-time|0s|is not positive",
      "service-tasks.retry-timeout-in-seconds|-1|cannot be tried again after PT-1S",
      "service-tasks.unmatched-max-backoff|1s|two seconds at least",
      "service-tasks.shutdown-grace|-1s|cannot wait for PT-1S",
      "user-tasks.schedule-delivery-fixed-rate-in-seconds|0|has to be a second at least",
      "user-tasks.job-types|''|one job type at least",
      "correlation.retry-window|-1s|is negative",
    ],
  )
  fun `a value that cannot work fails the start and names its property`(name: String, value: String, reason: String, output: CapturedOutput) {
    failingStart(*REQUIRED, "$PREFIX.$name=$value")

    assertThat(output.all).contains("APPLICATION FAILED TO START", "because of the property '$PREFIX.$name'.", reason, "Correct its value.")
  }

  @Test
  fun `the value of a header is in no text`(output: CapturedOutput) {
    val secret = "swördfish"

    failingStart(*REQUIRED, "$PREFIX.engine.headers.X-Api-Key=$secret")

    assertThat(output.all).contains("because of the property '$PREFIX.engine.headers'.", "X-Api-Key").doesNotContain(secret)
    assertThat("${ZenBpmAdapterProperties.Engine(headers = mapOf("X-Api-Key" to "swordfish"))}").doesNotContain("swordfish")
  }

  @Test
  fun `the client id is made once and names the host`() {
    context.withPropertyValues(*REQUIRED).run {
      val configuration = it.getBean(ZenBpmClientConfiguration::class.java)
      assertThat(it.getBean(ZenBpmClientConfiguration::class.java).clientId).isEqualTo(configuration.clientId)
    }

    assertThat(uniqueClientId { "orders-7f9" }).matches("orders-7f9-[0-9a-f]{8}").isNotEqualTo(uniqueClientId { "orders-7f9" })
    assertThat(uniqueClientId { "jürgens pc" }).matches("jrgenspc-[0-9a-f]{8}")
    assertThat(uniqueClientId { throw UnknownHostException("orders: Name or service not known") }).matches("zenbpm-client-[0-9a-f]{8}")
  }

  /** The metadata is written by hand, since the processor of Spring Boot does not see the default values of Kotlin. */
  @Test
  fun `the metadata has every property with its type and its default value`() {
    val metadata = checkNotNull(javaClass.getResourceAsStream("/META-INF/spring-configuration-metadata.json")).use { JsonMapper().readTree(it) }
    val described = metadata["properties"].values().associateBy { it["name"].stringValue() }
    val properties = propertiesOf(
      ZenBpmAdapterProperties(
        serviceTasks = ZenBpmAdapterProperties.ServiceTasks(ServiceTaskDeliveryStrategy.CUSTOM), userTasks = ZenBpmAdapterProperties.UserTasks(UserTaskDeliveryStrategy.CUSTOM)
      ), PREFIX
    )

    assertThat(described.keys).containsExactlyInAnyOrderElementsOf(properties.keys)
    assertThat(metadata["groups"].values().map { it["name"].stringValue() })
      .containsExactlyInAnyOrderElementsOf(properties.keys.map { it.substringBeforeLast('.') }.distinct())
    properties.forEach { (name, property) ->
      val entry = described.getValue(name)
      assertThat(entry["description"].stringValue()).describedAs(name).isNotBlank().endsWith(".")
      assertThat(entry["type"].stringValue().substringBefore('<')).describedAs(name).isEqualTo(property.type.javaObjectType.name)
      val default = entry["defaultValue"]
      if (name.endsWith(".delivery-strategy")) {
        assertThat(default).describedAs(name).isNull()
        assertThat(entry["description"].stringValue()).startsWith("Required.")
      } else {
        assertThat(default?.let { bound(it, property.type) } ?: if (property.type == Map::class) emptyMap<Any, Any>() else null).describedAs(name).isEqualTo(property.default)
      }
    }
  }

  private class Property(val type: KClass<*>, val default: Any?)

  /** What an application can set, by its full name. A group is a class within the properties. */
  private fun propertiesOf(group: Any, name: String): Map<String, Property> = checkNotNull(group::class.primaryConstructor).parameters.flatMap { parameter ->
    @Suppress("UNCHECKED_CAST")
    val value = (group::class.memberProperties.single { it.name == parameter.name } as KProperty1<Any, *>).get(group)
    val fullName = "$name.${checkNotNull(parameter.name).replace(Regex("[A-Z]")) { "-${it.value.lowercase()}" }}"
    val type = parameter.type.classifier as KClass<*>
    if (type.java.enclosingClass == ZenBpmAdapterProperties::class.java) checkNotNull(value).let { propertiesOf(it, fullName).entries.map { it.toPair() } }
    else listOf(fullName to Property(type, value))
  }.toMap()

  private fun bound(value: JsonNode, type: KClass<*>): Any? {
    val text = if (value.isArray) value.joinToString(",") { it.stringValue() } else value.asString()
    val bound = Binder(MapConfigurationPropertySource(mapOf("value" to text)))
    return if (type == Set::class) bound.bind("value", Bindable.setOf(String::class.java)).get() else bound.bind("value", type.javaObjectType).get()
  }

  private fun failingStart(vararg properties: String) {
    val application = SpringApplication(ClientOnly::class.java).apply { setWebApplicationType(WebApplicationType.NONE) }
    val failure = runCatching { application.run(*properties.map { "--$it" }.toTypedArray()).close() }.exceptionOrNull()
    assertThat(failure).isNotNull()
  }

  private companion object {
    const val PREFIX = ZenBpmAdapterProperties.PREFIX
    const val VARIABLE = "DEV_BPMCRAFTERS_PROCESSAPI_ADAPTER_ZENBPM"
    val REQUIRED = arrayOf("$PREFIX.enabled=true", "$PREFIX.service-tasks.delivery-strategy=SUBSCRIPTION", "$PREFIX.user-tasks.delivery-strategy=SCHEDULED")
  }
}
