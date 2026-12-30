/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

internal class ZenBpmExceptionTest {

  @ParameterizedTest
  @MethodSource("failures")
  fun `an explained failure is the same one with a sentence more`(failure: ZenBpmException) {
    val explained = failure.explained("Look for it.")

    assertThat(explained).hasSameClassAs(failure).hasMessage("POST /v1/x: went wrong. Look for it.").hasCause(failure)
    assertThat(listOf(explained.method, explained.path, explained.status)).containsExactly(failure.method, failure.path, failure.status)
  }

  @Test
  fun `one sentence after the other can be added`() {
    val explained = ZenBpmException.Permanent("went wrong", "POST", "/v1/x", 400).explained("Look for it.").explained("Or ask.")

    assertThat(explained).hasMessage("POST /v1/x: went wrong. Look for it. Or ask.")
  }

  private companion object {
    @JvmStatic
    fun failures() = listOf(
      ZenBpmException.Gone("went wrong", "POST", "/v1/x", 404),
      ZenBpmException.NotWaiting("went wrong", "POST", "/v1/x", 404),
      ZenBpmException.LockLost("went wrong", "POST", "/v1/x", 409),
      ZenBpmException.Permanent("went wrong", "POST", "/v1/x", 400),
      ZenBpmException.Unavailable("went wrong", "POST", "/v1/x", 503),
      ZenBpmException.Unavailable("went wrong", "POST", "/v1/x", null),
      ZenBpmException.OutcomeUnknown("went wrong", "POST", "/v1/x", 502),
      ZenBpmException.OutcomeUnknown("went wrong", "POST", "/v1/x", null),
    )
  }
}
