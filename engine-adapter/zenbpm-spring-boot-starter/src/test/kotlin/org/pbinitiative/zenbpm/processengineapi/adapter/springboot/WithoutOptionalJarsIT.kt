/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** An application that has none of what the starter declares as optional. In the JVM of the tests all of it is there. */
internal class WithoutOptionalJarsIT {

  @Test
  fun `the application starts without Jackson 3 and without Spring Boot's health`() {
    ApplicationJvm(
      "service-tasks.delivery-strategy=CUSTOM", "user-tasks.delivery-strategy=DISABLED",
      without = listOf("spring-boot-health", "spring-boot-jackson", "jackson-core-3", "jackson-databind-3", "jackson-module-kotlin-3", "spring-boot-test-autoconfigure"),
    ).use {
      it.awaitStart()

      assertThat(it.exitCode(30)).isZero()
      assertThat(it.output.single { line -> "PROCESS-ENGINE-ZENBPM-400" in line }).contains("through JacksonVariablesConverter")
    }
  }
}
