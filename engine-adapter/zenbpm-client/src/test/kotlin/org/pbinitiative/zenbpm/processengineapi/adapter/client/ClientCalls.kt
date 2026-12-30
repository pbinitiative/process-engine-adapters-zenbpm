/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import java.lang.reflect.Modifier
import java.time.Duration

/**
 * One call of a client method, for tests that hold for all of them.
 *
 * @property method name and first parameter, as [ClientCalls.methods] writes them
 * @property request what has to reach the engine, without the query
 * @property harmless whether the call may be repeated
 */
internal class ClientCall(val method: String, val request: String, val harmless: Boolean, val send: (ZenBpmRestClient) -> Any?) {
  override fun toString() = "$method: $request"
}

internal object ClientCalls {

  /** One entry per method of the client, and a second one where a parameter decides whether it may be repeated. */
  val all = listOf(
    ClientCall("status()", "GET /system/status", true) { it.status() },
    ClientCall("ready()", "GET /system/health/ready", true) { it.ready() },
    ClientCall("deployProcess(byte[])", "POST /v1/process-definitions", true) { it.deployProcess(ByteArray(1)) },
    ClientCall("processDefinition(long)", "GET /v1/process-definitions/1", true) { it.processDefinition(1) },
    ClientCall("processDefinitions(String)", "GET /v1/process-definitions", true) { it.processDefinitions("p") },
    ClientCall("deployDecisions(byte[])", "POST /v1/dmn-resource-definitions", true) { it.deployDecisions(ByteArray(1)) },
    ClientCall("evaluateDecision(String)", "POST /v1/decision-definitions/d%2F%20%2B1/evaluate", true) { it.evaluateDecision("d/ +1") },
    ClientCall("startInstance(String)", "POST /v1/process-instances", false) { it.startInstance("p") },
    ClientCall("startInstance(long)", "POST /v1/process-instances", false) { it.startInstance(1) },
    ClientCall("startInstanceAt(long)", "POST /v1/modify/start-process-instance", false) { it.startInstanceAt(1, listOf("task")) },
    ClientCall("instance(long)", "GET /v1/process-instances/1", true) { it.instance(1) },
    ClientCall("instances(InstanceFilter)", "GET /v1/process-instances", true) { it.instances(InstanceFilter()) },
    ClientCall("setVariables(long)", "PATCH /v1/process-instances/1/variables", true) { it.setVariables(1, mapOf("a" to 1)) },
    ClientCall("deleteVariable(long)", "DELETE /v1/process-instances/1/variables/a%20b", true) { it.deleteVariable(1, "a b") },
    ClientCall("history(long)", "GET /v1/process-instances/1/history", true) { it.history(1) },
    ClientCall("incidents(long)", "GET /v1/process-instances/1/incidents", true) { it.incidents(1) },
    ClientCall("job(long)", "GET /v1/jobs/1", true) { it.job(1) },
    ClientCall("jobs(JobFilter)", "GET /v1/jobs", true) { it.jobs(JobFilter()) },
    ClientCall("completeJob(long)", "POST /v1/jobs/1/complete", true) { it.completeJob(1) },
    ClientCall("failJob(long)", "POST /v1/jobs/1/fail", true) { it.failJob(1, JobFailure(deliveryToken = 1)) },
    ClientCall("failJob(long)", "POST /v1/jobs/1/fail", false) { it.failJob(1, JobFailure()) },
    ClientCall("extendLock(long)", "POST /v1/jobs/1/extend-lock", true) { it.extendLock(1, Duration.ofSeconds(1), "client", 1) },
    ClientCall("assignJob(long)", "POST /v1/jobs/1/assign", true) { it.assignJob(1, "jane") },
    ClientCall("publishMessage(String)", "POST /v1/messages", false) { it.publishMessage("m") },
  )

  /** The methods the client offers, but for the two that send nothing. */
  fun methods(): Set<String> = ZenBpmRestClient::class.java.declaredMethods
    .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && it.name !in setOf("close", "requireWritable") }
    .map { "${it.name}(${it.parameterTypes.firstOrNull()?.simpleName.orEmpty()})" }
    .toSet()
}
