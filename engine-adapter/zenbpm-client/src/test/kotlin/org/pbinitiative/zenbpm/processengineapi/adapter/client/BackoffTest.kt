/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Duration

internal class BackoffTest {

  @ParameterizedTest
  @CsvSource("1, 1000", "2, 2000", "3, 4000", "4, 8000", "5, 16000", "6, 30000", "7, 30000", "1000000, 30000")
  fun `a pause doubles from one second to thirty, less up to a fifth`(failures: Int, longest: Long) {
    val pauses = List(1000) { Backoff().pause(failures) }

    assertThat(pauses).allMatch { it <= Duration.ofMillis(longest) && it >= Duration.ofMillis(longest * 4 / 5) }
    assertThat(pauses.toSet().size).isGreaterThan(100)
  }
}
