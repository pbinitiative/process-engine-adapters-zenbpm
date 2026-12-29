/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import com.google.protobuf.RuntimeVersion
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

internal class ProtobufRuntimeCheckTest {

  private val runtime = "${RuntimeVersion.MAJOR}.${RuntimeVersion.MINOR}.${RuntimeVersion.PATCH}"

  @Test
  fun `the classes of the job stream run on the protobuf of the build`() {
    assertThat(ProtobufRuntimeCheck.gencodeVersion()).isEqualTo(runtime)
    ProtobufRuntimeCheck.requireCompatibleRuntime()
  }

  @Test
  fun `an older runtime is refused with what to do about it`() {
    val newer = "${RuntimeVersion.MAJOR}.${RuntimeVersion.MINOR + 1}.0"

    assertThatThrownBy { ProtobufRuntimeCheck.requireCompatibleRuntime(newer) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("com.google.protobuf:protobuf-java")
      .hasMessageContaining("to $newer")
      .hasMessageContaining("ZenBPM adapter")
  }

  @Test
  fun `a version the build did not fill in is a broken jar`() {
    assertThatThrownBy { ProtobufRuntimeCheck.requireCompatibleRuntime("\${protobuf.version}") }.hasMessageContaining("is no version of protobuf")
  }
}
