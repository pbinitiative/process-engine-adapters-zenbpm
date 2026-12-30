/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestAssertApi
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import java.util.function.Predicate

/**
 * Assertions on process instances, each repeated until it holds, the time is over, or it can never hold any more. The instance need not be one the test started.
 *
 * What is in a sub-process or a multi-instance element belongs to the instance, and what is in a process it called does not, see decision 49 in the repository's DECISIONS.md. A
 * restriction that does not fit the instance fails the assertion. Those to an element, `activityId`, `activityInstanceId` and `executionId`, are for tasks, incidents and the element an instance
 * waits at. The assertions about a path and about the end refuse them.
 */
internal class ZenBpmAssertApi(private val reader: InstanceReader, private val finder: TaskFinder, private val eventually: Eventually) : ProcessTestAssertApi {

  private val standing = Standing(reader)

  override fun getSupportedRestrictions(): Set<String> = SUPPORTED_RESTRICTIONS

  // Tasks

  override fun processWaitsInUserTask(instanceId: String, taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?): TaskInformation {
    ensureSupported(restrictions)
    requireSameInstance(instanceId, restrictions)
    val selection = TaskSelection(TaskKind.USER, taskDescriptionKey, restrictions + (CommonRestrictions.PROCESS_INSTANCE_ID to instanceId), predicate)
    return onInstance(instanceId, restrictions - OF_A_STEP) { instance ->
      if (instance.state.hasEnded) Finding.Never { "No $selection will be there any more. ${standing.of(instance.key)}" } else select(selection)
    }
  }

  override fun userTaskIsSelected(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?): TaskInformation {
    ensureSupported(restrictions)
    return eventually { select(TaskSelection(TaskKind.USER, taskDescriptionKey, restrictions, predicate)) }
  }

  override fun externalTaskIsSelected(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?): TaskInformation {
    ensureSupported(restrictions)
    return eventually { select(TaskSelection(TaskKind.EXTERNAL, taskDescriptionKey, restrictions, predicate)) }
  }

  private fun select(selection: TaskSelection): Finding<TaskInformation> {
    val found = finder.find(selection)
    found.matching.singleOrNull()?.let { return Finding.Holds(it) }
    return Finding.NotYet {
      if (found.matching.isEmpty()) "There is no $selection. ${others(found.others)}${instances(selection)}"
      else "There are ${found.matching.size} tasks and not one for: $selection. They are ${tasks(found.matching)}."
    }
  }

  private fun others(tasks: List<TaskInformation>) = if (tasks.isEmpty()) "" else "Others are there: ${tasks(tasks)}. "

  private fun instances(selection: TaskSelection): String {
    val instances = finder.keysOf(selection)
    if (instances.isEmpty()) return "The test has started no process instance."
    return instances.take(NAMED).joinToString(" ", transform = standing::of) + if (instances.size > NAMED) " And ${instances.size - NAMED} more instances." else ""
  }

  private fun tasks(tasks: List<TaskInformation>): String = tasks.take(NAMED).joinToString(postfix = if (tasks.size > NAMED) " and ${tasks.size - NAMED} more" else "") {
    "${it.taskId} at '${it.meta[CommonRestrictions.ACTIVITY_ID]}' of the instance ${it.meta[CommonRestrictions.PROCESS_INSTANCE_ID]}"
  }

  // Elements

  /** It can be restricted to one of several tokens that wait at the element. */
  override fun processWaitsInElement(instanceId: String, elementId: String, restrictions: Map<String, String>) {
    ensureSupported(restrictions)
    onInstance(instanceId, restrictions - OF_A_STEP) { instance ->
      val waits = reader.rowsOf(instance).filterNot { it.state.hasEnded }.mapNotNull { reader.instance(it.key) }.flatMap { it.activeElementInstances.orEmpty() }
        .any { it.elementId == elementId && it.state == Standing.WAITING && restrictions.fitStep(it.elementId, it.elementInstanceKey) }
      when {
        waits -> Finding.Holds(Unit)
        instance.state.hasEnded -> Finding.Never { "The process does not wait at '$elementId' and never will. ${standing.of(instance.key)}" }
        else -> Finding.NotYet { "The process does not wait at '$elementId'${ofAStep(restrictions)}. ${standing.of(instance.key)}" }
      }
    }
  }

  /** An element was passed when the instance entered it, also when it still waits there. A step that failed at its very beginning, as a gateway without a way out does, was not. */
  override fun processHasPassed(instanceId: String, restrictions: Map<String, String>, vararg elementIds: String) {
    requireElements(elementIds)
    onInstance(instanceId, restrictions) { instance ->
      val path = pathOf(instance)
      val missing = elementIds.toSet() - path.ids.toSet()
      if (missing.isEmpty()) Finding.Holds(Unit) else Finding.NotYet { "The process has not passed ${quoted(missing)}. It passed $path. ${standing.of(instance.key)}" }
    }
  }

  /** As [processHasPassed]. Other elements may be between those that are named, and one that was passed twice may be named twice, a multi-instance element once for each item. */
  override fun processHasPassedInOrder(instanceId: String, restrictions: Map<String, String>, vararg elementIds: String) {
    requireElements(elementIds)
    onInstance(instanceId, restrictions) { instance ->
      val path = pathOf(instance)
      var next = 0
      path.ids.forEach { if (next < elementIds.size && it == elementIds[next]) next++ }
      if (next == elementIds.size) Finding.Holds(Unit) else Finding.NotYet {
        val before = if (next == 0) "" else " after ${quoted(elementIds.take(next))}"
        "The process has not passed ${quoted(elementIds.asList())} in this order: '${elementIds[next]}' is missing$before. It passed $path. ${standing.of(instance.key)}"
      }
    }
  }

  /** Holds as soon as the elements were not passed when it looks. The process may still be on its way to them. */
  override fun processHasNotPassed(instanceId: String, restrictions: Map<String, String>, vararg elementIds: String) {
    requireElements(elementIds)
    onInstance(instanceId, restrictions) { instance ->
      val path = pathOf(instance)
      val passed = elementIds.toSet() intersect path.ids.toSet()
      if (passed.isEmpty()) Finding.Holds(Unit) else Finding.Never { "The process has passed ${quoted(passed)}. It passed $path." }
    }
  }

  private fun pathOf(instance: ProcessInstanceRef) = Path(reader.historyOf(reader.rowsOf(instance)).map { it.elementId to it.isSequenceFlow })

  /** What an instance entered, in its order. The text leaves out the sequence flows, and the middle of a long path. */
  private class Path(private val elements: List<Pair<String, Boolean>>) {

    val ids: List<String> get() = elements.map { it.first }

    override fun toString(): String {
      val steps = elements.filterNot { it.second }.map { it.first }
      val shown = if (steps.size <= 40) steps else steps.take(10) + "(${steps.size - 40} more)" + steps.takeLast(30)
      return if (shown.isEmpty()) "nothing" else shown.joinToString(" > ")
    }
  }

  // The instance

  override fun processIsFinished(instanceId: String, restrictions: Map<String, String>): Unit = onInstance(instanceId, restrictions) { instance ->
    when (instance.state) {
      ProcessInstanceState.COMPLETED -> Finding.Holds(Unit)
      ProcessInstanceState.TERMINATED -> Finding.Never { "The process instance $instanceId was cancelled and will never be finished." }
      else -> Finding.NotYet { "The process is not finished. ${standing.of(instance.key)}" }
    }
  }

  /** Also for an incident that was resolved. It can be restricted to an element, for one in a sub-process to the one inside. */
  override fun processHasIncidents(instanceId: String, restrictions: Map<String, String>) {
    ensureSupported(restrictions)
    onInstance(instanceId, restrictions - OF_A_STEP) { instance ->
      val incidents = reader.incidentsOf(reader.rowsOf(instance)).filter { restrictions.fitStep(it.elementId, it.elementInstanceKey) }
      if (incidents.isNotEmpty()) Finding.Holds(Unit)
      else Finding.NotYet { "The process has no incident${ofAStep(restrictions)}. ${standing.of(instance.key)}" }
    }
  }

  private fun ofAStep(restrictions: Map<String, String>) = restrictions.filterKeys { it in OF_A_STEP }.ifEmpty { null }?.let { " with $it" }.orEmpty()

  /** Repeats [attempt] with the instance as it is, once it is there and fits the [restrictions]. */
  private fun <T> onInstance(instanceId: String, restrictions: Map<String, String>, attempt: (ProcessInstanceRef) -> Finding<T>): T {
    ensureSupported(restrictions)
    requireSameInstance(instanceId, restrictions)
    val ofAStep = restrictions.keys intersect OF_A_STEP
    require(ofAStep.isEmpty()) { "$ofAStep restricts nothing here, since the assertion is about the path or the end of the whole process instance." }
    val key = instanceKeyOf(instanceId)
    return eventually {
      val instance = reader.instance(key) ?: return@eventually Finding.NotYet { "The engine has no process instance $key." }
      val meta = instance.meta()
      val unfit = restrictions.withEffect().filter { (name, value) -> meta[name] != value }.keys
      if (unfit.isEmpty()) attempt(instance)
      else Finding.Never { "The process instance $key is not the one the assertion is restricted to: " + unfit.joinToString { "'$it' is ${meta[it]?.let { value -> "'$value'" }} and not '${restrictions[it]}'" } + "." }
    }
  }

  private fun requireSameInstance(instanceId: String, restrictions: Map<String, String>) = restrictions[CommonRestrictions.PROCESS_INSTANCE_ID].let {
    require(it == null || it == instanceId) { "The assertion is about the process instance $instanceId and is restricted to another one, $it." }
  }

  private fun requireElements(elementIds: Array<out String>) = require(elementIds.isNotEmpty()) { "The assertion names no element, so it would always hold." }

  private fun quoted(ids: Collection<String>) = ids.joinToString { "'$it'" }

  private companion object {
    /** How many instances or tasks a text names. */
    const val NAMED = 5
  }
}
