/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

/** The few REST calls these tests need. The module knows no client of the engine. */
internal class EngineRequests(private val address: String) {

  fun get(path: String): HttpResponse<String> = send(request(path).GET())

  fun post(path: String, contentType: String, body: String): HttpResponse<String> =
    send(request(path).header("Content-Type", contentType).POST(BodyPublishers.ofString(body)))

  private fun request(path: String) = HttpRequest.newBuilder(URI("$address$path")).timeout(Duration.ofSeconds(10))

  private fun send(request: HttpRequest.Builder) = HttpClient.newHttpClient().send(request.build(), BodyHandlers.ofString())
}
