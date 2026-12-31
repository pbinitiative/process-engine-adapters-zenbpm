/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.HistoryEntry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.IncidentRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.everyPage
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import javax.xml.stream.XMLStreamException

/**
 * Reads what a test asks of an instance. The engine keeps a sub-process and the body of a multi-instance element as rows of their own, and says nothing of what is in them at the row
 * around them. So an instance is read row by row, see decision 49 in the repository's DECISIONS.md.
 *
 * That takes several requests, and the instance may move between them: something may have left one row and not have been in the next one yet.
 * No request is repeated.
 */
internal class InstanceReader(private val calls: EngineCalls, private val historyPageSize: Int = ZenBpmRestClient.MAX_HISTORY_PAGE_SIZE) {

  fun instance(key: Long): ProcessInstanceRef? = calls.once { instance(key) }

  fun job(key: Long): JobRef? = calls.once { job(key) }

  /** The rows right below one, ended or not. They do not tell their active elements. */
  fun childrenOf(row: ProcessInstanceRef): List<ProcessInstanceRef> = everyPage { calls.once { instances(InstanceFilter(parentProcessInstanceKey = row.key, includeChildProcesses = true), it) } }.toList()

  /** The row of an instance and those of its sub-processes and multi-instance elements at any depth, each behind the one around it. They do not tell their active elements. */
  fun rowsOf(instance: ProcessInstanceRef): List<ProcessInstanceRef> = below(instance) { it.isPartOfParent }

  /** The rows of an instance that have not ended, and those of the processes it called, and so on. */
  fun activeRowsOfAll(instance: ProcessInstanceRef): List<ProcessInstanceRef> = below(instance) { !it.state.hasEnded }.filter { !it.state.hasEnded }

  private fun below(row: ProcessInstanceRef, wanted: (ProcessInstanceRef) -> Boolean): List<ProcessInstanceRef> =
    listOf(row) + childrenOf(row).filter(wanted).flatMap { below(it, wanted) }

  /** The sub-processes a row entered itself, each under the key a token has that waits there. An event sub-process is none of them. */
  fun subProcessesEnteredBy(row: ProcessInstanceRef): Map<Long, HistoryEntry> = enteredBy(row).filter { it.elementType == "SUB_PROCESS" }.associateBy { it.key }

  /** The first element a row entered, or `null` when it has not entered any. */
  fun firstEnteredBy(row: ProcessInstanceRef): HistoryEntry? = enteredBy(row).filterNot { it.isSequenceFlow }.minWithOrNull(IN_ORDER)

  /** The sub-processes of the model a row runs. */
  fun modelOf(row: ProcessInstanceRef): SubProcessesOfModel {
    val bpmn = checkNotNull(calls.once { processDefinition(row.processDefinitionKey) }?.bpmnData) { "The engine does not tell the model of the process instance ${row.key}." }
    return try {
      SubProcessesOfModel(bpmn)
    } catch (e: XMLStreamException) {
      throw IllegalStateException("The model of the process instance ${row.key} cannot be read.", e)
    }
  }

  /** Whether an incident of the row itself is still open. */
  fun hasOpenIncident(row: ProcessInstanceRef): Boolean = incidentsOf(listOf(row)).any { it.resolvedAt == null }

  private fun enteredBy(row: ProcessInstanceRef): List<HistoryEntry> = everyPage { calls.once { history(row.key, it, historyPageSize) } }.toList()

  /**
   * What the rows entered, the sequence flows included, in the order in which it happened. The engine notes a multi-instance element once at the row around it and once more for each item. It
   * is here as often as it has items, and once when it has none.
   */
  fun historyOf(rows: List<ProcessInstanceRef>): List<HistoryEntry> {
    val histories = rows.associate { row -> row.key to enteredBy(row).toMutableList() }
    rows.filter { it.processType == ProcessType.MULTI_INSTANCE }.forEach { body ->
      val first = histories.getValue(body.key).filterNot { it.isSequenceFlow }.minWithOrNull(IN_ORDER) ?: return@forEach
      val around = histories[body.parentProcessInstanceKey] ?: return@forEach
      // In a loop there may be several, each with a body of its own.
      around.filter { it.elementId == first.elementId && IN_ORDER.compare(it, first) < 0 }.maxWithOrNull(IN_ORDER)?.let(around::remove)
    }
    return histories.values.flatten().sortedWith(IN_ORDER)
  }

  /** All incidents of the rows, also those that were resolved. */
  fun incidentsOf(rows: List<ProcessInstanceRef>): List<IncidentRef> = rows.flatMap { row -> everyPage { calls.once { incidents(row.key, it) } } }

  /** The engine refuses a list whose jobs have more than four mebibytes of variables together. Of one row that is not to be expected in a test, so it is not read in smaller pieces. */
  fun activeJobsOf(rows: List<ProcessInstanceRef>): List<JobRef> =
    rows.flatMap { row -> everyPage { calls.once { jobs(JobFilter(processInstanceKey = row.key, state = JobState.ACTIVE), it) } } }

  companion object {
    /** The engine sorts by time alone, and a start event and the flow behind it often have the same one. */
    val IN_ORDER: Comparator<HistoryEntry> = compareBy({ it.createdAt }, { it.key })
  }
}

internal val HistoryEntry.isSequenceFlow: Boolean get() = elementType == "SEQUENCE_FLOW"

/** The key an instance has in the engine. */
internal fun instanceKeyOf(instanceId: String): Long = requireNotNull(instanceId.toLongOrNull()) { "'$instanceId' is no process instance of ZenBPM, whose ids are numbers." }

/** Whether the row is a piece of the one above it and no instance of its own. */
internal val ProcessInstanceRef.isPartOfParent: Boolean get() = processType == ProcessType.SUBPROCESS || processType == ProcessType.MULTI_INSTANCE

/** `false` also for one that has failed, which goes on when its incidents are resolved, and for a state this version of the adapter does not know. */
internal val ProcessInstanceState.hasEnded: Boolean get() = this == ProcessInstanceState.COMPLETED || this == ProcessInstanceState.TERMINATED

/** What a test can be told of an instance, and restrict an assertion to, under the names a task has in its meta. */
internal fun ProcessInstanceRef.meta(): Map<String, String> = listOfNotNull(
  CommonRestrictions.PROCESS_INSTANCE_ID to "$key",
  CommonRestrictions.PROCESS_DEFINITION_ID to "$processDefinitionKey",
  bpmnProcessId?.let { CommonRestrictions.PROCESS_DEFINITION_KEY to it },
  businessKey?.let { CommonRestrictions.BUSINESS_KEY to it },
).toMap()
