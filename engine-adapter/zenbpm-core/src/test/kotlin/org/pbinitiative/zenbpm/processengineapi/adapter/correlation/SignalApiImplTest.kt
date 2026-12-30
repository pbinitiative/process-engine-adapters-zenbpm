/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.correlation

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.PayloadSupplier
import dev.bpmcrafters.processengineapi.correlation.SendSignalCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.spy

internal class SignalApiImplTest {

  private val api = SignalApiImpl()

  /** Also one with a tenant, which every other API accepts, and one with a restriction nobody knows. */
  @Test
  fun `every signal fails its future with the same exception, and its payload is not asked for`() {
    val restrictions = listOf(emptyMap(), mapOf(CommonRestrictions.TENANT_ID to "secret"), mapOf("unknown" to "secret"))

    val failures = restrictions.map { api.sendSignal(SendSignalCmd("closing", UNREAD, it)).exceptionNow() }

    assertThat(failures).allSatisfy {
      assertThat(it).isInstanceOf(UnsupportedOperationException::class.java).hasMessageContainingAll("'closing'", "ZenBPM has no signals").hasMessageNotContaining("secret")
    }
  }

  @ParameterizedTest
  @EnumSource(ExecutionMode::class)
  fun `the execution mode changes nothing`(mode: ExecutionMode) {
    val command = spy(SendSignalCmd("closing", UNREAD)) { on { executionMode() } doReturn mode }

    assertThat(api.sendSignal(command).exceptionNow()).isInstanceOf(UnsupportedOperationException::class.java).hasMessageContaining("ZenBPM has no signals")
  }

  @Test
  fun `no restriction is supported, and the meta info is empty and no error`() {
    assertThat(api.getSupportedRestrictions()).isEmpty()
    assertThat(api.meta(api)).isNotNull()
  }

  private companion object {
    val UNREAD = PayloadSupplier { error("The payload was asked for.") }
  }
}
