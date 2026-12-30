/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSnapshots
import java.util.function.Predicate

/** @property keyName what the description key of such a task is, see decision 18 in the repository's DECISIONS.md */
internal enum class TaskKind(val text: String, val keyName: String) {
  USER("user task", "the element"),
  EXTERNAL("external task", "the job type");

  fun isMeant(key: String?, job: JobRef): Boolean = key == null || key == if (this == USER) job.elementId else job.type
}

/** Which tasks a test asks for. */
internal class TaskSelection(val kind: TaskKind, val key: String?, val restrictions: Map<String, String>, val predicate: Predicate<TaskInformation>?) {
  override fun toString(): String =
    kind.text + key?.let { " of ${kind.keyName} '$it'" }.orEmpty() + (if (restrictions.isEmpty()) "" else " with $restrictions") + (if (predicate == null) "" else " that the predicate accepts")
}

/** Finds the tasks that wait, in the instances a test started and in the processes those called. A selection that names an instance looks there, whoever started it. */
internal class TaskFinder(private val reader: InstanceReader, private val snapshots: TaskSnapshots, private val started: StartedInstances) {

  /** @property others are of the same kind and not what was asked for */
  class Found(val matching: List<TaskInformation>, val others: List<TaskInformation>)

  fun find(selection: TaskSelection): Found {
    val restrictions = selection.restrictions.withEffect()
    val rows = keysOf(selection).mapNotNull(reader::instance).flatMap(reader::activeRowsOfAll)
    val (matching, others) = reader.activeJobsOf(rows)
      .filter { snapshots.isUserTask(it) == (selection.kind == TaskKind.USER) }
      .mapNotNull { job -> snapshots.informationOf(job)?.let { job to it } }
      .partition { (job, task) ->
        selection.kind.isMeant(selection.key, job) && restrictions.all { (name, value) -> task.meta[name] == value } && selection.predicate?.test(task) != false
      }
    return Found(matching.map { it.second }, others.map { it.second })
  }

  /** The instances a selection looks into. */
  fun keysOf(selection: TaskSelection): List<Long> = selection.restrictions[CommonRestrictions.PROCESS_INSTANCE_ID]?.let { listOfNotNull(it.toLongOrNull()) } ?: started.all
}
