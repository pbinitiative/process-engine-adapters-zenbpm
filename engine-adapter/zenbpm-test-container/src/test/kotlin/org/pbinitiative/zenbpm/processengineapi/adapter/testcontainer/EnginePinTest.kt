/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource

internal class EnginePinTest {

  @Test
  fun `the pin of the root POM is filled in and well formed`() {
    assertThat(ZenBpmEngineContainer.pinnedCommit()).hasSize(40)
    assertThat(ZenBpmEngineContainer.pinnedImage().asCanonicalNameString()).isEqualTo(EnginePin.image)
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
    strings = [
      "", "0123456789ab", "0123456789ABCDEF0123456789ABCDEF01234567", "0123456789abcdef0123456789abcdef01234567 ", "v1.11.0",
    ]
  )
  fun `anything but a full commit is refused`(commit: String?) {
    assertThatThrownBy { EnginePin.checkedCommit(commit) }
      .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("'zenbpm.commit'").hasMessageContaining("root POM")
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = [" ", "zenbpm", "ghcr.io/pbinitiative/zenbpm", "localhost:5000/zenbpm", "zenbpm:a b", "$DIGEST_IMAGE_WITH_TAG", "zenbpm@sha256:01234567"])
  fun `an image without a version, or with a malformed one, is refused`(image: String?) {
    assertThatThrownBy { EnginePin.checkedImage(image) }
      .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("'zenbpm.image'").hasMessageContaining("root POM")
  }

  @Test
  fun `a property Maven has not filled in is reported as that`() {
    assertThatThrownBy { EnginePin.checkedCommit("\${zenbpm.commit}") }.hasMessageContaining("Maven has not filled it in")
    assertThatThrownBy { EnginePin.checkedImage("\${zenbpm.image}") }.hasMessageContaining("Maven has not filled it in")
  }

  @ParameterizedTest
  @ValueSource(strings = ["zenbpm:a1c174fe0ba2", "ghcr.io/pbinitiative/zenbpm:dev", "localhost:5000/zenbpm:v1.11.0", "ghcr.io/pbinitiative/zenbpm@$DIGEST"])
  fun `an image with a tag or a digest is accepted, from a registry as well`(image: String) {
    assertThat(EnginePin.checkedImage(image)).isEqualTo(image)
  }

  private companion object {
    const val DIGEST = "sha256:0000000000000000000000000000000000000000000000000000000000000000"
    const val DIGEST_IMAGE_WITH_TAG = "ghcr.io/pbinitiative/zenbpm:dev@$DIGEST"
  }
}
