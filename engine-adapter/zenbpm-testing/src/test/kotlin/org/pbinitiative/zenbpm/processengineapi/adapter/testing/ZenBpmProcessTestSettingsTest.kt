/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Duration

internal class ZenBpmProcessTestSettingsTest {

  @Test
  fun `without a setting it is the tested engine in a container`() {
    val settings = settings()

    assertThat((settings.engine as TestedEngine.InContainer).image).isNull()
    assertThat(settings.polling.pollInterval).isEqualTo(Duration.ofMillis(100))
    assertThat(settings.polling.timeout).isEqualTo(Duration.ofSeconds(15))
    assertThat(settings.userTaskJobTypes).containsExactly("user-task-type")
  }

  @Test
  fun `every setting is read`() {
    val inContainer = settings("zenbpm.image" to "example.com/zenbpm:next", "zenbpm.timeout" to "PT1M", "zenbpm.poll-interval" to "PT0.05S", "zenbpm.user-task-job-types" to "approvals, reviews")
    val running = settings("zenbpm.rest-address" to "http://localhost:8080/", "zenbpm.grpc-address" to "localhost:9090", "zenbpm.test-mode" to "true").engine as TestedEngine.Running

    assertThat((inContainer.engine as TestedEngine.InContainer).image?.asCanonicalNameString()).isEqualTo("example.com/zenbpm:next")
    assertThat(inContainer.polling.timeout).isEqualTo(Duration.ofMinutes(1))
    assertThat(inContainer.polling.pollInterval).isEqualTo(Duration.ofMillis(50))
    assertThat(inContainer.userTaskJobTypes).containsExactlyInAnyOrder("approvals", "reviews")
    assertThat(running.restAddress).isEqualTo("http://localhost:8080")
    assertThat(running.grpcAddress).isEqualTo("localhost:9090")
    assertThat(running.testMode).isTrue()
  }

  @Test
  fun `an engine that runs is not taken for one in test mode`() {
    val running = settings("zenbpm.rest-address" to "http://localhost:8080", "zenbpm.grpc-address" to "localhost:9090").engine as TestedEngine.Running

    assertThat(running.testMode).isFalse()
  }

  @ParameterizedTest
  @CsvSource(
    "zenbpm.image, UPPER CASE",
    "zenbpm.image, ''",
    "zenbpm.timeout, 15s",
    "zenbpm.timeout, PT0S",
    "zenbpm.poll-interval, -PT1S",
    "zenbpm.user-task-job-types, 'approvals,,reviews'",
    "zenbpm.test-mode, 'yes'",
  )
  fun `a value that cannot be used is refused, with the name of its setting`(name: String, value: String) {
    assertThatThrownBy { settings(name to value) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageStartingWith("The setting '$name' cannot be '$value'.")
  }

  @ParameterizedTest
  @CsvSource(
    "zenbpm.rest-address, localhost:8080, localhost:8080",
    "zenbpm.rest-address, http://ann:s3cret@localhost:8080, must not carry a user",
    "zenbpm.rest-address, http://localhost:8080?token=s3cret, is not of the form",
    "zenbpm.grpc-address, http://localhost:9090, http://localhost:9090",
    "zenbpm.grpc-address, ann:s3cret@localhost:9090, must not carry a user",
    "zenbpm.grpc-address, '', blank",
  )
  fun `an address that cannot be used is refused, and is not in the text when it may have a password`(name: String, value: String, text: String) {
    assertThatThrownBy { settings(name to value) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageStartingWith("The setting '$name' cannot be used.").hasMessageContaining(text)
      .hasStackTraceContaining(name).extracting { it.stackTraceToString() }.asString().doesNotContain("s3cret")
  }

  @Test
  fun `a misspelt name is refused, and one of somebody else is not`() {
    assertThatThrownBy { settings("zenbpm.time-out" to "PT1S") }.hasMessageContaining("zenbpm.time-out").hasMessageContaining("zenbpm.timeout")

    assertThat(settings("spring.application.name" to "shop", "zenbpmx" to "1").engine).isInstanceOf(TestedEngine.InContainer::class.java)
  }

  @Test
  fun `settings that do not go together are refused`() {
    assertThatThrownBy { settings("zenbpm.rest-address" to "http://localhost:8080") }.hasMessageContaining("'zenbpm.grpc-address' is missing")
    assertThatThrownBy { settings("zenbpm.grpc-address" to "localhost:9090") }.hasMessageContaining("'zenbpm.rest-address' is missing")
    assertThatThrownBy { settings("zenbpm.test-mode" to "true") }.hasMessageContaining("zenbpm.test-mode").hasMessageContaining("zenbpm.rest-address")
    assertThatThrownBy { settings("zenbpm.rest-address" to "http://localhost:8080", "zenbpm.grpc-address" to "localhost:9090", "zenbpm.image" to "zenbpm:next") }
      .hasMessageContaining("Leave one of them out")
  }

  private fun settings(vararg settings: Pair<String, String>) = ZenBpmProcessTestSettings.from(mapOf(*settings))
}
