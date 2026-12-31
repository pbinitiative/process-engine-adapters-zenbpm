/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Whether a JVM ends depends on all of its threads, so each test has one of its own. */
internal class KeepAliveIT {

  @Test
  fun `an application stays while tasks are delivered to it, and ends when it is closed`() {
    ApplicationJvm().use {
      it.awaitStart()

      assertThat(it.exitCode(4)).describedAs("ended by itself").isNull()
      it.closeApplication()

      assertThat(it.exitCode(30)).describedAs("ended when it was closed").isZero()
    }
  }

  @Test
  fun `user tasks alone keep it as well`() {
    ApplicationJvm("service-tasks.delivery-strategy=CUSTOM").use {
      it.awaitStart()

      assertThat(it.exitCode(4)).describedAs("ended by itself").isNull()
    }
  }

  @ParameterizedTest
  @ValueSource(strings = ["CUSTOM", "DISABLED"])
  fun `an application the adapter delivers nothing to ends when it is done`(userTasks: String) {
    ApplicationJvm("service-tasks.delivery-strategy=CUSTOM", "user-tasks.delivery-strategy=$userTasks").use {
      it.awaitStart()

      assertThat(it.exitCode(30)).describedAs("ended by itself").isZero()
    }
  }

  @Test
  fun `Spring Boot can keep such an application`() {
    ApplicationJvm("service-tasks.delivery-strategy=CUSTOM", "user-tasks.delivery-strategy=CUSTOM", "spring.main.keep-alive=true").use {
      it.awaitStart()

      assertThat(it.exitCode(4)).describedAs("ended by itself").isNull()
    }
  }
}
