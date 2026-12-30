/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.correlation.CorrelationApi
import dev.bpmcrafters.processengineapi.correlation.SignalApi
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.UserTaskModificationApi
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestRuntimeApis
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.correlation.CorrelationApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.correlation.SignalApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.process.StartProcessApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenDeliveries
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenUserTasks
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSubscriptionListener
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmServiceTaskCompletionApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmTaskSubscriptionApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmUserTaskCompletionApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmUserTaskModificationApiImpl

/** The APIs of the adapter, as an application gets them. Only the start is watched, for the instances of the test. */
internal class ZenBpmRuntimeApis(
  commands: EngineCommands,
  started: StartedInstances,
  repository: SubscriptionRepository,
  deliveries: List<TaskSubscriptionListener>,
  userTaskJobTypes: Set<String>,
  openDeliveries: OpenDeliveries,
  openUserTasks: OpenUserTasks,
) : ProcessTestRuntimeApis {

  private val start = RememberingStartProcessApi(StartProcessApiImpl(commands), started)
  private val subscriptions = ZenBpmTaskSubscriptionApiImpl(repository, deliveries, userTaskJobTypes)
  private val userTaskCompletion = ZenBpmUserTaskCompletionApiImpl(commands, openUserTasks)
  private val userTaskModification = ZenBpmUserTaskModificationApiImpl(commands, openUserTasks)
  private val serviceTaskCompletion = ZenBpmServiceTaskCompletionApiImpl(commands, openDeliveries)
  private val correlation = CorrelationApiImpl(commands)
  private val signal = SignalApiImpl()
  private val deployment = DeploymentApiImpl(commands)

  override fun startProcessApi(): StartProcessApi = start
  override fun taskSubscriptionApi(): TaskSubscriptionApi = subscriptions
  override fun userTaskCompletionApi(): UserTaskCompletionApi = userTaskCompletion
  override fun userTaskModificationApi(): UserTaskModificationApi = userTaskModification
  override fun serviceTaskCompletionApi(): ServiceTaskCompletionApi = serviceTaskCompletion
  override fun correlationApi(): CorrelationApi = correlation
  override fun signalApi(): SignalApi = signal
  override fun deploymentApi(): DeploymentApi = deployment
}
