/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.pbinitiative.zenbpm.processengineapi.adapter.client.Repetition.HARMFUL
import org.pbinitiative.zenbpm.processengineapi.adapter.client.Repetition.HARMLESS
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DecisionResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DeployedResource
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.EngineStatus
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.HistoryEntry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.IncidentRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.Page
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessDefinitionRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.Readiness
import java.time.Duration
import java.time.Instant

/**
 * The calls of the engine's REST API the adapter needs, one method each, and [requireWritable], which sends nothing.
 *
 * Every method blocks until the engine answered or the request timeout passed. It throws a [ZenBpmException] whose class says what the
 * caller can do. A read of something the engine does not have is `null` and no exception. Lists are read page by page, ordered by key
 * where the engine can, so that rows added meanwhile do not shift the next page; [everyPage] reads them to the end.
 *
 * It repeats nothing; [ZenBpmCommandRetry] repeats what may be repeated. The JDK's client sends a `GET` a second time when the connection
 * broke, and does so with every call when the system property `jdk.httpclient.enableAllMethodRetry` is set. Do not set it: a start could
 * happen twice.
 *
 * Threads may share one client.
 *
 * @param variables turns variables into JSON and back
 */
class ZenBpmRestClient(
  private val configuration: ZenBpmClientConfiguration,
  variables: VariablesConverter = JacksonVariablesConverter(),
) : AutoCloseable {

  private val json = EngineJson(variables)
  private val http = EngineHttp(configuration, json)

  // The engine

  fun status(): EngineStatus =
    read(EngineCall("GET", "/system/status", HARMLESS), SystemStatus::class.java).let { EngineStatus(it.build.version, it.git.commitId) }

  /** Whether the engine takes calls. That it does not is an answer and no failure. */
  fun ready(): Readiness {
    val answer = http.send(EngineCall("GET", "/system/health/ready", HARMLESS, expected = setOf(200, 503)))
    // A proxy answers 503 as well when it does not reach the engine, with a page of its own.
    val reasons = if (answer.status == 200) emptyList() else runCatching { json.read(answer.body.orEmpty(), Health::class.java).reasons }.getOrNull()
    return Readiness(answer.status == 200, reasons.orEmpty().map(configuration::withoutSecrets))
  }

  // Definitions

  /** Deploys a BPMN file with one process. */
  fun deployProcess(bpmn: ByteArray): DeployedResource =
    deploy(EngineCall("POST", "/v1/process-definitions", HARMLESS), bpmn) { json.read(it, ProcessDefinitionCreated::class.java).key }

  fun processDefinition(processDefinitionKey: Long): ProcessDefinitionRef? =
    readOrNull(EngineCall("GET", "/v1/process-definitions/$processDefinitionKey", HARMLESS, expected = OR_NOT_FOUND)) {
      json.read(it, ProcessDefinitionRef::class.java)
    }

  /** The versions of one process, or of all with `null`. */
  fun processDefinitions(bpmnProcessId: String? = null, onlyLatest: Boolean = false, page: Int = 1, size: Int = MAX_PAGE_SIZE): Page<ProcessDefinitionRef> {
    val query = mapOf("bpmnProcessId" to bpmnProcessId, "onlyLatest" to onlyLatest) + byKey(page, size)
    return read(EngineCall("GET", "/v1/process-definitions", HARMLESS, query)) { json.readPage(it, ProcessDefinitionRef::class.java, page, size) }
  }

  /** Deploys a DMN file with all its decisions. */
  fun deployDecisions(dmn: ByteArray): DeployedResource =
    deploy(EngineCall("POST", "/v1/dmn-resource-definitions", HARMLESS), dmn) { json.read(it, DmnResourceDefinitionCreated::class.java).key }

  /**
   * Evaluates a decision. A repeat adds a second evaluation to the engine's history, which does no harm.
   *
   * @param versionTag takes the version with this tag instead of the latest one
   */
  fun evaluateDecision(decisionId: String, variables: Map<String, Any?> = emptyMap(), versionTag: String? = null): DecisionResult {
    val call = EngineCall("POST", "/v1/decision-definitions/${segment(decisionId)}/evaluate", HARMLESS)
    val answer = send(
      call,
      "bindingType" to if (versionTag == null) "latest" else "versionTag",
      "versionTag" to versionTag,
      "variables" to json.variables(variables),
    )
    return answer.read(json::readDecision)
  }

  // Process instances

  /** Starts the latest version of a process. */
  fun startInstance(bpmnProcessId: String, variables: Map<String, Any?> = emptyMap(), businessKey: String? = null): ProcessInstanceRef =
    start("bpmnProcessId" to bpmnProcessId, variables, businessKey)

  /** Starts one version of a process. */
  fun startInstance(processDefinitionKey: Long, variables: Map<String, Any?> = emptyMap(), businessKey: String? = null): ProcessInstanceRef =
    start("processDefinitionKey" to processDefinitionKey, variables, businessKey)

  private fun start(process: Pair<String, Any>, variables: Map<String, Any?>, businessKey: String?): ProcessInstanceRef {
    val call = EngineCall("POST", "/v1/process-instances", HARMFUL)
    return send(call, process, "variables" to json.variables(variables), "businessKey" to businessKey).read(::readInstance)
  }

  /** Starts an instance with a token at each of [elementIds]. The engine takes no business key here, and its answer names no tokens. */
  fun startInstanceAt(processDefinitionKey: Long, elementIds: List<String>, variables: Map<String, Any?> = emptyMap()): ProcessInstanceRef {
    require(elementIds.isNotEmpty()) { "At least one element to start at is needed." }
    val call = EngineCall("POST", "/v1/modify/start-process-instance", HARMFUL)
    return send(call, "processDefinitionKey" to processDefinitionKey, "startingElementIds" to elementIds, "variables" to json.variables(variables))
      .read { json.read(it, ProcessInstanceRef::class.java) }
  }

  fun instance(processInstanceKey: Long): ProcessInstanceRef? =
    readOrNull(EngineCall("GET", "/v1/process-instances/$processInstanceKey", HARMLESS, expected = OR_NOT_FOUND), ::readInstance)

  // Without them an instance would look like one that has no token left.
  private fun readInstance(answer: String): ProcessInstanceRef = json.read(answer, ProcessInstanceRef::class.java).also {
    if (it.activeElementInstances == null) throw UnreadableAnswer("'activeElementInstances' is missing")
  }

  fun instances(filter: InstanceFilter, page: Int = 1, size: Int = MAX_PAGE_SIZE): Page<ProcessInstanceRef> {
    val query = mapOf(
      "bpmnProcessId" to filter.bpmnProcessId,
      "processDefinitionKey" to filter.processDefinitionKey,
      "businessKey" to filter.businessKey,
      "parentProcessInstanceKey" to filter.parentProcessInstanceKey,
      "state" to filter.state?.wireName,
      "includeChildProcesses" to filter.includeChildProcesses,
      "createdFrom" to filter.createdFrom,
      "activityId" to filter.elementId,
    ) + byKey(page, size)
    return read(EngineCall("GET", "/v1/process-instances", HARMLESS, query)) { json.readPartitionedPage(it, ProcessInstanceRef::class.java, page, size) }
  }

  /**
   * Sets variables of an active instance and leaves its others as they are.
   *
   * The engine looks for the instance first, and in a cluster it asks a node that may lag behind. So a [ZenBpmException.Permanent] with the
   * status `404` for an instance that was started a moment ago need not be the last word.
   */
  fun setVariables(processInstanceKey: Long, variables: Map<String, Any?>) {
    send(EngineCall("PATCH", "/v1/process-instances/$processInstanceKey/variables", HARMLESS), "variables" to json.variables(variables))
  }

  /**
   * Checks that [variables] can be sent, for a caller who does something else before that. It asks the engine nothing.
   *
   * @throws IllegalArgumentException when a value cannot be written as JSON, as every method that sends it does
   */
  fun requireWritable(variables: Map<String, Any?>) {
    json.variables(variables)
  }

  /**
   * Deletes a variable of an active instance, and says whether there was one. An instance the engine does not know has none either.
   *
   * The engine looks for the variable first, and in a cluster it asks a node that may lag behind. So `false` for a variable that was set a
   * moment ago need not mean that it is gone.
   */
  fun deleteVariable(processInstanceKey: Long, name: String): Boolean {
    val path = "/v1/process-instances/$processInstanceKey/variables/${segment(name)}"
    return http.send(EngineCall("DELETE", path, HARMLESS, expected = OR_NOT_FOUND)).status != 404
  }

  /** The elements an instance entered, the oldest first. Empty for an instance the engine does not know. */
  fun history(processInstanceKey: Long, page: Int = 1, size: Int = MAX_HISTORY_PAGE_SIZE): Page<HistoryEntry> {
    val query = mapOf("sortBy" to "createdAt", "sortOrder" to "asc") + paging(page, size, MAX_HISTORY_PAGE_SIZE)
    return read(EngineCall("GET", "/v1/process-instances/$processInstanceKey/history", HARMLESS, query)) {
      json.readPage(it, HistoryEntry::class.java, page, size)
    }
  }

  /** The incidents of an instance, the resolved ones included. Empty for an instance the engine does not know. */
  fun incidents(processInstanceKey: Long, page: Int = 1, size: Int = MAX_PAGE_SIZE): Page<IncidentRef> =
    read(EngineCall("GET", "/v1/process-instances/$processInstanceKey/incidents", HARMLESS, paging(page, size))) {
      json.readPage(it, IncidentRef::class.java, page, size)
    }

  // Jobs

  fun job(jobKey: Long): JobRef? =
    readOrNull(EngineCall("GET", "/v1/jobs/$jobKey", HARMLESS, expected = OR_NOT_FOUND)) { json.read(it, JobRef::class.java) }

  fun jobs(filter: JobFilter, page: Int = 1, size: Int = MAX_PAGE_SIZE): Page<JobRef> {
    val query = mapOf(
      "jobType" to filter.type,
      "processInstanceKey" to filter.processInstanceKey,
      "assignee" to filter.assignee,
      "state" to filter.state?.wireName,
    ) + byKey(page, size)
    return read(EngineCall("GET", "/v1/jobs", HARMLESS, query)) { json.readPartitionedPage(it, JobRef::class.java, page, size) }
  }

  /** Completes a job. The engine answers a second completion like the first one. */
  fun completeJob(jobKey: Long, variables: Map<String, Any?> = emptyMap()) {
    send(EngineCall("POST", "/v1/jobs/$jobKey/complete", HARMLESS), "variables" to json.variables(variables))
  }

  fun failJob(jobKey: Long, failure: JobFailure) {
    send(
      EngineCall("POST", "/v1/jobs/$jobKey/fail", if (failure.deliveryToken == null) HARMFUL else HARMLESS),
      "message" to failure.message,
      "errorCode" to failure.errorCode,
      "variables" to failure.variables?.let(json::variables),
      "retries" to failure.retries,
      "retryBackoff" to failure.retryBackoff?.let(::wholeSeconds),
      "clientId" to failure.clientId,
      "deliveryToken" to failure.deliveryToken,
    )
  }

  /**
   * Locks a job that was delivered over the job stream for [duration] from now, whatever is left of its lock. A fraction of a second is
   * rounded up, and the engine lowers a duration above its maximum without saying so.
   *
   * [ZenBpmException.LockLost] says that this delivery does not hold the job any more. The engine does not look whether the job still waits:
   * the lock of one whose instance was cancelled can be extended as well.
   *
   * @param clientId the client id of the stream the job was delivered to
   * @param deliveryToken the delivery whose lock is meant. Without it the engine would extend the lock of a later delivery to the same
   *   client, which somebody else works on.
   * @return when the lock lapses, on the clock of the engine
   */
  fun extendLock(jobKey: Long, duration: Duration, clientId: String, deliveryToken: Long): Instant {
    require(duration > Duration.ZERO) { "A lock cannot be extended by $duration." }
    val call = EngineCall("POST", "/v1/jobs/$jobKey/extend-lock", HARMLESS)
    return send(call, "clientId" to clientId, "deliveryToken" to deliveryToken, "lockDuration" to wholeSeconds(duration))
      .read { json.read(it, LockExtendedAnswer::class.java) }.lockUntil
  }

  /** Assigns a job to a user, or to nobody with `null`. The engine takes this for a job that has ended as well. */
  fun assignJob(jobKey: Long, assignee: String?) {
    send(EngineCall("POST", "/v1/jobs/$jobKey/assign", HARMLESS), "assignee" to assignee.orEmpty())
  }

  // Messages

  /** Publishes a message. Without a [correlationKey] it goes to whatever waits for the name alone, which usually is a start event. */
  fun publishMessage(name: String, correlationKey: String? = null, variables: Map<String, Any?> = emptyMap()): MessageResult {
    val call = EngineCall("POST", "/v1/messages", HARMFUL)
    val answer = send(call, "messageName" to name, "correlationKey" to correlationKey, "variables" to json.variables(variables))
    return answer.read { if (it.isBlank()) MessageResult() else json.read(it, MessageResult::class.java) }
  }

  /**
   * Ends the client. A call that waits for its answer fails as if the answer was lost, so end the commands first that have to be known. A
   * call after this one is an [IllegalStateException].
   */
  override fun close() = http.close()

  private fun send(call: EngineCall, vararg fields: Pair<String, Any?>): EngineAnswer =
    http.send(call, "application/json", json.write(*fields).encodeToByteArray())

  private fun deploy(call: EngineCall, file: ByteArray, key: (String) -> Long): DeployedResource {
    val answer = http.send(call, "application/octet-stream", file)
    return DeployedResource(answer.read(key), created = answer.status == 201)
  }

  private fun <T : Any> read(call: EngineCall, type: Class<T>): T = read(call) { json.read(it, type) }

  private fun <T : Any> read(call: EngineCall, reader: (String) -> T): T = http.send(call).read(reader)

  private fun <T : Any> readOrNull(call: EngineCall, reader: (String) -> T): T? {
    val answer = http.send(call)
    return if (answer.status == 404) null else answer.read(reader)
  }

  private fun <T> EngineAnswer.read(reader: (String) -> T): T {
    val body = requireBody()
    return try {
      reader(body)
    } catch (e: UnreadableAnswer) {
      throw ZenBpmErrors.unreadable(call, status, "was answered with $status, but the answer cannot be read: ${e.message}", e)
    }
  }

  companion object {

    /** The most rows the engine puts on a page, except for the history. */
    const val MAX_PAGE_SIZE = 100

    const val MAX_HISTORY_PAGE_SIZE = 1000

    private val OR_NOT_FOUND = setOf(200, 204, 404)

    private fun byKey(page: Int, size: Int) = mapOf("sortBy" to "key", "sortOrder" to "asc") + paging(page, size)

    private fun paging(page: Int, size: Int, max: Int = MAX_PAGE_SIZE): Map<String, Any> {
      require(page >= 1) { "Pages are counted from 1, and $page was asked for." }
      require(size in 1..max) { "A page of $size rows was asked for, and the engine has 1 to $max of them." }
      return mapOf("page" to page, "size" to size)
    }

    /** The engine refuses a fraction of a second. Rounding up never makes a pause or a lock shorter than asked for. */
    internal fun wholeSeconds(duration: Duration): String = "PT${duration.seconds + if (duration.nano > 0) 1 else 0}S"
  }
}
