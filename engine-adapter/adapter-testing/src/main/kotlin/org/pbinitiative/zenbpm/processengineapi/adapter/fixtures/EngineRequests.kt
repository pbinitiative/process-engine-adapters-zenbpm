/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.fixtures

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

/** Calls the engine at [address] without the adapter's client: for what the client does not offer, and to see an answer as it is. */
class EngineRequests(private val address: String) {

  private val http = HttpClient.newHttpClient()

  fun get(path: String): HttpResponse<String> = send(request(path).GET())

  fun post(path: String, json: String): HttpResponse<String> =
    send(request(path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(json)))

  /** Deploys a model, to `/v1/process-definitions` or `/v1/dmn-resource-definitions`. */
  fun deploy(path: String, model: TestModel): HttpResponse<String> =
    send(request(path).header("Content-Type", "application/octet-stream").POST(BodyPublishers.ofByteArray(model.content)))

  /** Cancels an instance, which the adapter never does. */
  fun cancel(processInstanceKey: Long) {
    val answer = send(request("/v1/process-instances/$processInstanceKey/cancel").POST(BodyPublishers.noBody()))
    check(answer.statusCode() == 204) { "The instance $processInstanceKey was not cancelled: ${answer.statusCode()} ${answer.body()}" }
  }

  /** Resolves an incident, which the adapter never does either: a job that failed is active again. */
  fun resolve(incidentKey: Long) {
    val answer = post("/v1/incidents/$incidentKey/resolve", "{}")
    check(answer.statusCode() == 201) { "The incident $incidentKey was not resolved: ${answer.statusCode()} ${answer.body()}" }
  }

  private fun request(path: String) = HttpRequest.newBuilder(URI("$address$path")).timeout(Duration.ofSeconds(10))

  private fun send(request: HttpRequest.Builder) = http.send(request.build(), BodyHandlers.ofString())
}
