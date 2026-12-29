/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import java.net.URI
import java.net.http.HttpRequest
import java.time.Duration

/**
 * Where the engine is, and how the client talks to it. What cannot work is refused here and not by the first call.
 *
 * @param restAddress base address of the REST API without `/v1`. It may carry the path of a proxy.
 * @property grpcAddress address of the job stream, as `host:port`
 * @property grpcPlaintext `false` for TLS, which a proxy in front of the engine offers
 * @property clientId names this application instance on the job stream. The engine refuses a second stream with the same one.
 * @property requestTimeout how long one REST call may take, its answer included
 * @property headers fixed headers for every REST call and for the job stream, for a proxy that authenticates, see decision 34 in the
 *   repository's DECISIONS.md. Their values are secrets: nothing here or in the client puts one into a text, not even where a proxy quotes
 *   it. One shorter than four characters is taken for no secret.
 */
class ZenBpmClientConfiguration(
  restAddress: String,
  val grpcAddress: String,
  val clientId: String,
  val grpcPlaintext: Boolean = true,
  val requestTimeout: Duration = Duration.ofSeconds(10),
  headers: Map<String, String> = emptyMap(),
) {

  val restAddress: String = restAddress.trim().trimEnd('/')
  val headers: Map<String, String> = headers.toMap()

  // A value, and what follows a scheme such as Bearer. The longest first, since one may be part of another.
  private val secrets = this.headers.values.map { it.trim() }.flatMap { listOf(it, it.substringAfter(' ').trim()) }
    .distinct().filter { it.length >= SHORTEST_SECRET }.sortedByDescending { it.length }

  init {
    requireRestAddress()
    require('@' !in grpcAddress) { "The gRPC address of the engine must not carry a user. Use a header instead." }
    require(grpcAddress.isNotBlank() && "://" !in grpcAddress && grpcAddress.substringAfterLast(':').toIntOrNull() in 1..65535) {
      "The gRPC address '$grpcAddress' of the engine is not of the form host:port."
    }
    require(clientId.isNotBlank() && clientId.all { it in PRINTABLE }) {
      "The client id '$clientId' has to consist of printable ASCII characters, because it is sent in a header."
    }
    require(requestTimeout > Duration.ZERO) { "The request timeout $requestTimeout is not positive." }
    this.headers.forEach { (name, value) -> requireHeader(name, value) }
    val names = this.headers.keys.groupBy { it.lowercase() }.values
    require(names.all { it.size == 1 }) { "The headers ${names.first { it.size > 1 }} are the same one, since case does not count." }
  }

  private fun requireRestAddress() {
    val uri = runCatching { URI(restAddress) }.getOrNull()
    // A password in the address would show up in the text of an exception. Where one may be the address is not quoted, whether it can be
    // parsed or not.
    val quoted = if (restAddress.any { it in "@?#" }) "" else " '$restAddress'"
    require(uri?.rawAuthority?.contains('@') != true) { "The REST address of the engine must not carry a user. Use a header instead." }
    require(uri?.host != null || uri?.rawAuthority?.contains('_') != true) {
      "The REST address$quoted of the engine has an underscore in its host name, which the HTTP client of the JDK does not take."
    }
    require(uri != null && uri.scheme?.lowercase() in setOf("http", "https") && uri.host != null && uri.rawQuery == null && uri.rawFragment == null) {
      "The REST address$quoted of the engine is not of the form http://host:port or https://host:port."
    }
    require(!restAddress.endsWith("/v1")) { "The REST address$quoted of the engine must not end with /v1, the client adds that." }
  }

  private fun requireHeader(name: String, value: String) {
    require(HEADER_NAME.matches(name)) { "The header name '$name' may only have letters, digits, '-', '_' and '.', for gRPC takes no other." }
    val lowercase = name.lowercase()
    require(lowercase !in OWN_HEADERS && !lowercase.startsWith("grpc-") && !lowercase.endsWith("-bin")) {
      "The header '$name' is set by the client, or has a meaning of its own in gRPC, and cannot be configured."
    }
    require(value.all { it in PRINTABLE }) { "The value of the header '$name' has to consist of printable ASCII characters." }
    try {
      HttpRequest.newBuilder().header(name, value)
    } catch (e: IllegalArgumentException) {
      // not as the cause: the JDK may quote the value
      throw IllegalArgumentException("The HTTP client of the JDK does not let anyone set the header '$name'.")
    }
  }

  /** A [text] of the other side, for an exception, a log or a state: whoever refuses a header may quote its value. */
  internal fun withoutSecrets(text: String): String = secrets.fold(text) { rest, secret -> rest.replace(secret, "***") }

  override fun toString() = "ZenBpmClientConfiguration(restAddress=$restAddress, grpcAddress=$grpcAddress, grpcPlaintext=$grpcPlaintext, " +
    "clientId=$clientId, requestTimeout=$requestTimeout, headers=${headers.keys})"

  private companion object {
    val PRINTABLE = ' '..'~'
    val HEADER_NAME = Regex("[0-9A-Za-z_.-]+")
    val OWN_HEADERS = setOf("accept", "content-type", "client_id", "te", "user-agent")
    const val SHORTEST_SECRET = 4
  }
}
