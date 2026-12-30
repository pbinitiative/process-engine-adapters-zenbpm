/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestAssertApi
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.util.function.Predicate

/** Assertions on the instances of a test, each repeated until it holds or the time is over. */
internal class ZenBpmAssertApi(private val calls: EngineCalls, private val eventually: Eventually) : ProcessTestAssertApi {

  override fun getSupportedRestrictions(): Set<String> = emptySet()

  override fun processWaitsInUserTask(instanceId: String, taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?) = notYet()
  override fun processWaitsInElement(instanceId: String, elementId: String, restrictions: Map<String, String>) = notYet()
  override fun userTaskIsSelected(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?) = notYet()
  override fun externalTaskIsSelected(taskDescriptionKey: String?, restrictions: Map<String, String>, predicate: Predicate<TaskInformation>?) = notYet()
  override fun processHasPassed(instanceId: String, restrictions: Map<String, String>, vararg elementIds: String) = notYet()
  override fun processHasPassedInOrder(instanceId: String, restrictions: Map<String, String>, vararg elementIds: String) = notYet()
  override fun processHasNotPassed(instanceId: String, restrictions: Map<String, String>, vararg elementIds: String) = notYet()
  override fun processHasIncidents(instanceId: String, restrictions: Map<String, String>) = notYet()

  override fun processIsFinished(instanceId: String, restrictions: Map<String, String>): Unit = eventually {
    val state = calls.once { instance(instanceId.toLong()) }?.state
    if (state == ProcessInstanceState.COMPLETED) Finding.Holds(Unit) else Finding.NotYet { "The instance $instanceId is not finished but ${state?.wireName}." }
  }

  private fun notYet(): Nothing = throw UnsupportedOperationException("Not built yet.")
}
