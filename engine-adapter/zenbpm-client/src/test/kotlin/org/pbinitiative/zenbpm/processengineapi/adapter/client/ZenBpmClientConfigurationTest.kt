/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

internal class ZenBpmClientConfigurationTest {

  @ParameterizedTest
  @ValueSource(strings = ["http://localhost:8080", "https://engine.example.com", "https://example.com/zen/bpm", "http://[::1]:8080"])
  fun `takes an address, with or without a slash at its end`(address: String) {
    assertThat(configuration(rest = address).restAddress).isEqualTo(address)
    assertThat(configuration(rest = "$address/").restAddress).isEqualTo(address)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "localhost:8080", "ftp://localhost", "http://", "http://a b", "http://localhost?a=b", "http://localhost#a", "http://localhost/v1", "http://localhost/v1/"])
  fun `refuses what is no address of the REST API`(address: String) {
    assertThatThrownBy { configuration(rest = address) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("REST address")
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      "https://jane:secret@localhost", "https://jane:secret@my_host", "https://jane:secret@local host", "https://jane:sec%ret@localhost",
      "jane:secret@localhost:8080", "https://jane:secret@localhost/v1", "https://localhost?token=secret", "https://local host?token=secret",
      "https://localhost#secret",
    ]
  )
  fun `refuses a secret in the address, and does not repeat it`(address: String) {
    assertThatThrownBy { configuration(rest = address) }
      .isInstanceOf(IllegalArgumentException::class.java).hasNoCause()
      .message().contains("REST address").doesNotContain("secret", "sec%ret")
  }

  @Test
  fun `quotes an address without a secret, and says what is wrong with an underscore`() {
    assertThatThrownBy { configuration(rest = "localhost:8080") }.hasMessageContaining("'localhost:8080'")
    assertThatThrownBy { configuration(rest = "http://my_engine:8080") }.hasMessageContaining("'http://my_engine:8080'").hasMessageContaining("underscore")
  }

  @ParameterizedTest
  @ValueSource(strings = ["jane:secret@localhost:9090", "jane:secret@localhost", "http://jane:secret@localhost:9090"])
  fun `refuses a user in the address of the job stream, and does not repeat the password`(address: String) {
    assertThatThrownBy { configuration(grpc = address) }
      .isInstanceOf(IllegalArgumentException::class.java).message().contains("gRPC address").doesNotContain("secret")
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "localhost", "http://localhost:9090", "localhost:", "localhost:abc", "localhost:0", "localhost:65536"])
  fun `refuses what is no address of the job stream`(address: String) {
    assertThatThrownBy { configuration(grpc = address) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("gRPC address")
  }

  @Test
  fun `refuses a client id no header can carry, and a timeout that ends at once`() {
    listOf("", " ", "zürich", "a\nb").forEach { id ->
      assertThatThrownBy { configuration(clientId = id) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("client id")
    }
    listOf(Duration.ZERO, Duration.ofSeconds(-1)).forEach { timeout ->
      assertThatThrownBy { configuration(timeout = timeout) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("timeout")
    }
  }

  @ParameterizedTest
  @ValueSource(
    strings = [
      // the client's own
      "Accept", "content-type", "client_id", "TE", "User-Agent",
      // refused by the HTTP client of the JDK
      "Host", "connection", "Content-Length", "expect", "Upgrade",
      // with a meaning in gRPC, or refused there
      "grpc-timeout", "token-bin", "a b", "x:y", "", "x!",
    ]
  )
  fun `refuses a header the client cannot send, and does not repeat its value`(name: String) {
    assertThatThrownBy { configuration(headers = mapOf(name to "secret")) }
      .isInstanceOf(IllegalArgumentException::class.java).hasNoCause()
      .message().contains("'$name'").doesNotContain("secret")
  }

  @ParameterizedTest
  @ValueSource(strings = ["sec\nret", "sec\rret", "secrét", "sec\u0000ret", "sec\tret"])
  fun `refuses a header value no header can carry, and does not repeat it`(value: String) {
    assertThatThrownBy { configuration(headers = mapOf("Authorization" to value)) }
      .isInstanceOf(IllegalArgumentException::class.java).hasNoCause()
      .message().contains("Authorization").doesNotContain("ret")
  }

  @Test
  fun `refuses the same header twice`() {
    assertThatThrownBy { configuration(headers = mapOf("X-Token" to "a", "x-token" to "b")) }
      .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("X-Token")
  }

  @Test
  fun `names its headers in a text, and not their values`() {
    val configuration = configuration(headers = mapOf("Authorization" to "Bearer secret"))

    assertThat(configuration.headers).containsEntry("Authorization", "Bearer secret")
    assertThat(configuration.toString()).contains("Authorization").doesNotContain("secret")
  }

  @Test
  fun `takes the values of its headers out of a text, and what follows a scheme as well`() {
    val headers = mapOf("Authorization" to "Bearer secret", "X-Longer" to "secret-and-more", "X-Tenant" to "abc", "X-Empty" to "")

    assertThat(configuration(headers = headers).withoutSecrets("Bearer secret, secret-and-more, my-secret-1, abc")).isEqualTo("***, ***, my-***-1, abc")
    assertThat(configuration().withoutSecrets("secret")).isEqualTo("secret")
  }

  private fun configuration(
    rest: String = "http://localhost:8080",
    grpc: String = "localhost:9090",
    clientId: String = "client",
    timeout: Duration = Duration.ofSeconds(1),
    headers: Map<String, String> = emptyMap(),
  ) = ZenBpmClientConfiguration(rest, grpc, clientId, requestTimeout = timeout, headers = headers)
}
