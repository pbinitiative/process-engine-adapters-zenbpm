/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestQueryApi
import org.pbinitiative.zenbpm.processengineapi.adapter.task.RefreshableDelivery
import java.util.function.Predicate

/**
 * Looks at the instances of a test without waiting. An engine that cannot be asked fails the query. A query for tasks first delivers what waits for a handler of the test, see decision 49 in the repository's DECISIONS.md.
 *
 * The tasks are those of the instances the test started and of the processes these called. With the restriction to a process instance they are those of that instance alone, which
 * need not be one of the test. A task in a called process names the called instance as its own, see decision 12 in the repository's DECISIONS.md.
 */
internal class ZenBpmQueryApi(private val userTasks: RefreshableDelivery, private val reader: InstanceReader, private val finder: TaskFinder) : ProcessTestQueryApi {

  override fun getSupportedRestrictions(): Set<String> = SUPPORTED_RESTRICTIONS

  /** @param taskDescriptionKey the id of the element */
  override fun findUserTasks(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?): List<TaskInformation> =
    find(TaskSelection(TaskKind.USER, taskDescriptionKey, restrictions, predicate))

  /**
   * Also the tasks a listener of the model waits for, at a user task too.
   *
   * @param taskDescriptionKey the job type
   */
  override fun findExternalTasks(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?): List<TaskInformation> =
    find(TaskSelection(TaskKind.EXTERNAL, taskDescriptionKey, restrictions, predicate))

  private fun find(selection: TaskSelection): List<TaskInformation> {
    ensureSupported(selection.restrictions)
    userTasks.refresh()
    return finder.find(selection).matching
  }

  /** Also for an instance the test did not start. */
  override fun getProcessInformation(instanceId: String): ProcessInformation? =
    instanceId.toLongOrNull()?.let(reader::instance)?.let { ProcessInformation(instanceId = "${it.key}", meta = it.meta()) }
}
