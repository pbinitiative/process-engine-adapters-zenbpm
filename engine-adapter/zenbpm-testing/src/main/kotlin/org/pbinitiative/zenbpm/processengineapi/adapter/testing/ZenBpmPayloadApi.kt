/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.testing.api.ProcessTestPayloadApi
import org.pbinitiative.zenbpm.processengineapi.adapter.client.JacksonVariablesConverter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSnapshots
import java.time.Duration

/** Reads and changes the variables of process instances and tasks, also of those the test did not start. Every map is a copy. */
internal class ZenBpmPayloadApi(private val calls: EngineCalls, private val snapshots: TaskSnapshots) : ProcessTestPayloadApi {

  private val json = JacksonVariablesConverter()

  /**
   * Sets variables of an instance that has not ended, and returns when they are there to be read. A handler of a user task that is open is not told of them: that takes a change through
   * the modification API.
   *
   * A value the engine keeps in another form than it was sent, as it does with a whole number above two to the fifty-third, cannot be told from one that has not arrived. So the wait
   * ends after two seconds, and that is no failure.
   */
  override fun updateProcessPayload(instanceId: String, payload: Map<String, Any?>) {
    val key = keyOf(instanceId)
    if (payload.isEmpty()) return
    // The node that is asked may not know an instance that was started a moment ago.
    calls.readUntil(FRESH, { refusalOf { setVariables(key, payload) } }) { it == null }?.let { throw it }
    val sent = comparable(json.fromJson(json.toJson(payload)))
    calls.readUntil(FRESH, { instance(key) }) { row -> row != null && comparable(row.variables.filterKeys(payload::containsKey)) == sent }
  }

  /** The variables of the process instance. Those of a sub-process stay in it, unless the model maps them. */
  override fun getProcessPayload(instanceId: String): Map<String, Any?> {
    val key = keyOf(instanceId)
    val row = calls.readUntil(FRESH, { instance(key) }) { it != null } ?: throw NoSuchElementException("The engine has no process instance $key.")
    return row.variables
  }

  /** That of a user task as its handler would get it now, and that of another task as its worker gets it. */
  override fun getTaskPayload(taskId: String): Map<String, Any?> = snapshots.payloadOf(taskId)

  private fun refusalOf(change: () -> Unit): ZenBpmException? = try {
    null.also { change() }
  } catch (e: ZenBpmException) {
    if (e.status == 404) e else throw e
  }

  private fun keyOf(instanceId: String): Long = requireNotNull(instanceId.toLongOrNull()) { "'$instanceId' is no process instance of ZenBPM, whose ids are numbers." }

  /** The value as the engine keeps it, which has one kind of number only. */
  private fun comparable(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.mapValues { comparable(it.value) }
    is List<*> -> value.map(::comparable)
    is Number -> value.toDouble()
    else -> value
  }

  private companion object {
    /** How long a node that lags behind may not have seen what another one wrote. */
    val FRESH: Duration = Duration.ofSeconds(2)
  }
}
