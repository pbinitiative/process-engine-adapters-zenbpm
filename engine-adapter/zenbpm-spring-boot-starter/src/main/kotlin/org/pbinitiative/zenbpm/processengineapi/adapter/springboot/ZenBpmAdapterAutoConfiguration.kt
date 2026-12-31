/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import dev.bpmcrafters.processengineapi.correlation.CorrelationApi
import dev.bpmcrafters.processengineapi.correlation.SignalApi
import dev.bpmcrafters.processengineapi.decision.EvaluateDecisionApi
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.impl.task.ObservedServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.impl.task.ObservedUserTaskCompletionApi
import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.springboot.lifecycle.ProcessApplicationLifecycleAutoConfiguration
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.TaskExecutionObserver
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.UserTaskCompletionApi
import dev.bpmcrafters.processengineapi.task.UserTaskModificationApi
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmEngineWait
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmJobStream
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.correlation.CorrelationApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.correlation.SignalApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.decision.EvaluateDecisionApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.process.StartProcessApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ConcurrentSubscriptionRepository
import org.pbinitiative.zenbpm.processengineapi.adapter.task.JobEnricher
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenDeliveries
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenUserTasks
import org.pbinitiative.zenbpm.processengineapi.adapter.task.PullUserTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.RefreshableDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.SubscribingServiceTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSubscriptionListener
import org.pbinitiative.zenbpm.processengineapi.adapter.task.UserTaskDeliveryStrategy
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmServiceTaskCompletionApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmTaskSubscriptionApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmUserTaskCompletionApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmUserTaskModificationApiImpl
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Lazy

/**
 * The Process Engine API on ZenBPM, and what the delivery of tasks consists of. Every bean gives way to one of the same type that the application has, and an
 * application chooses among the APIs of several engines by the names of the beans, which are those of the other adapters with `zenbpm` in them.
 *
 * With every strategy there are the APIs to complete and to change tasks: they need no delivery of the adapter, see decision 17 in the repository's DECISIONS.md.
 */
@AutoConfiguration(after = [ZenBpmClientAutoConfiguration::class], before = [ProcessApplicationLifecycleAutoConfiguration::class])
@ConditionalOnZenBpmAdapterEnabled
class ZenBpmAdapterAutoConfiguration {

  @Bean("zenbpm-engine-connection")
  @ConditionalOnMissingBean
  fun zenBpmEngineConnection(client: ZenBpmRestClient, properties: ZenBpmAdapterProperties): ZenBpmEngineConnection =
    ZenBpmEngineConnection(client, properties.engine.commandRetryTime)

  /** Not lazy: nobody asks for it. It is there with every strategy, because an application may send commands without having tasks. */
  @Bean("zenbpm-startup-check")
  @Lazy(false)
  @ConditionalOnMissingBean
  fun zenBpmStartupCheck(
    lifecycle: ProcessApplicationLifecycle,
    client: ZenBpmRestClient,
    configuration: ZenBpmClientConfiguration,
    properties: ZenBpmAdapterProperties,
  ): ZenBpmStartupCheck = ZenBpmStartupCheck(lifecycle, ZenBpmEngineWait(client, configuration.restAddress), properties.engine.startupWait)

  @Bean("zenbpm-engine-commands")
  @ConditionalOnMissingBean
  fun zenBpmEngineCommands(connection: ZenBpmEngineConnection): EngineCommands = connection.commands

  @Bean("zenbpm-start-process-api")
  @ConditionalOnMissingBean
  fun zenBpmStartProcessApi(commands: EngineCommands): StartProcessApi = StartProcessApiImpl(commands)

  @Bean("zenbpm-correlation-api")
  @ConditionalOnMissingBean
  fun zenBpmCorrelationApi(commands: EngineCommands, properties: ZenBpmAdapterProperties): CorrelationApi = CorrelationApiImpl(commands, properties.correlation.retryWindow)

  /** Refuses every signal, see decision 26 in the repository's DECISIONS.md. */
  @Bean("zenbpm-signal-api")
  @ConditionalOnMissingBean
  fun zenBpmSignalApi(): SignalApi = SignalApiImpl()

  @Bean("zenbpm-deploy-api")
  @ConditionalOnMissingBean
  fun zenBpmDeploymentApi(commands: EngineCommands): DeploymentApi = DeploymentApiImpl(commands)

  @Bean("zenbpm-evaluate-decision-api")
  @ConditionalOnMissingBean
  fun zenBpmEvaluateDecisionApi(commands: EngineCommands): EvaluateDecisionApi = EvaluateDecisionApiImpl(commands)

  /**
   * One of the application's own has to be safe for concurrent use, and to hand out the very objects it was given: subscriptions are told apart by identity, also when they
   * are ended.
   */
  @Bean("zenbpm-subscription-repository")
  @ConditionalOnMissingBean
  fun zenBpmSubscriptionRepository(): SubscriptionRepository = ConcurrentSubscriptionRepository()

  /** What the deliveries read about process instances, remembered for both. */
  @Bean("zenbpm-job-enricher")
  @ConditionalOnMissingBean
  fun zenBpmJobEnricher(commands: EngineCommands): JobEnricher = JobEnricher(commands.calls)

  /** The service tasks this application instance holds. One for the delivery and the completion: with two, no completion would end a task. */
  @Bean("zenbpm-open-deliveries")
  @ConditionalOnMissingBean
  fun zenBpmOpenDeliveries(): OpenDeliveries = OpenDeliveries()

  /** The user tasks this application instance knows, shared like [zenBpmOpenDeliveries]. */
  @Bean("zenbpm-open-user-tasks")
  @ConditionalOnMissingBean
  fun zenBpmOpenUserTasks(repository: SubscriptionRepository): OpenUserTasks = OpenUserTasks(repository)

  @Bean("zenbpm-service-task-delivery")
  @ConditionalOnServiceTaskDeliveryStrategy(ServiceTaskDeliveryStrategy.SUBSCRIPTION)
  @ConditionalOnMissingBean
  fun zenBpmServiceTaskDelivery(
    stream: ZenBpmJobStream,
    commands: EngineCommands,
    configuration: ZenBpmClientConfiguration,
    repository: SubscriptionRepository,
    openDeliveries: OpenDeliveries,
    properties: ZenBpmAdapterProperties,
    enricher: JobEnricher,
  ): SubscribingServiceTaskDelivery = SubscribingServiceTaskDelivery(
    stream = stream,
    calls = commands.calls,
    clientId = configuration.clientId,
    subscriptionRepository = repository,
    openDeliveries = openDeliveries,
    configuration = properties.serviceTasks.deliveryConfiguration(),
    enricher = enricher,
  )

  @Bean("zenbpm-user-task-delivery")
  @ConditionalOnUserTaskDeliveryStrategy(UserTaskDeliveryStrategy.SCHEDULED)
  @ConditionalOnMissingBean(RefreshableDelivery::class)
  fun zenBpmUserTaskDelivery(
    commands: EngineCommands,
    repository: SubscriptionRepository,
    openUserTasks: OpenUserTasks,
    properties: ZenBpmAdapterProperties,
    enricher: JobEnricher,
  ): PullUserTaskDelivery = PullUserTaskDelivery(commands.calls, repository, openUserTasks, properties.userTasks.jobTypes, enricher)

  /** Every [TaskSubscriptionListener] is told of the subscriptions, so a delivery of the application's own needs to be nothing more than one of them. */
  @Bean("zenbpm-task-subscription-api")
  @ConditionalOnMissingBean
  fun zenBpmTaskSubscriptionApi(
    repository: SubscriptionRepository,
    listeners: ObjectProvider<TaskSubscriptionListener>,
    observers: ObjectProvider<TaskExecutionObserver>,
    properties: ZenBpmAdapterProperties,
  ): TaskSubscriptionApi = ZenBpmTaskSubscriptionApiImpl(
    subscriptionRepository = repository,
    listeners = listeners.orderedStream().toList(),
    userTaskJobTypes = properties.userTasks.jobTypes,
    observers = observers.orderedStream().toList(),
    userTaskDeliveryStrategy = properties.userTasks.deliveryStrategy,
  )

  @Bean("zenbpm-service-task-completion")
  @ConditionalOnMissingBean
  fun zenBpmServiceTaskCompletionApi(
    commands: EngineCommands,
    openDeliveries: OpenDeliveries,
    observers: ObjectProvider<TaskExecutionObserver>,
    properties: ZenBpmAdapterProperties,
  ): ServiceTaskCompletionApi =
    ObservedServiceTaskCompletionApi(ZenBpmServiceTaskCompletionApiImpl(commands, openDeliveries, properties.serviceTasks.retryTimeout), observers.orderedStream().toList())

  @Bean("zenbpm-user-task-completion")
  @ConditionalOnMissingBean
  fun zenBpmUserTaskCompletionApi(commands: EngineCommands, openUserTasks: OpenUserTasks, observers: ObjectProvider<TaskExecutionObserver>): UserTaskCompletionApi =
    ObservedUserTaskCompletionApi(ZenBpmUserTaskCompletionApiImpl(commands, openUserTasks), observers.orderedStream().toList())

  @Bean("zenbpm-user-task-modification")
  @ConditionalOnMissingBean
  fun zenBpmUserTaskModificationApi(commands: EngineCommands, openUserTasks: OpenUserTasks): UserTaskModificationApi =
    ZenBpmUserTaskModificationApiImpl(commands, openUserTasks)

  /** Not lazy, also when the application makes its beans lazily: nobody asks for this one, and without it nothing is delivered. */
  @Bean("zenbpm-delivery-lifecycle")
  @Lazy(false)
  @ConditionalOnMissingBean
  fun zenBpmDeliveryLifecycle(
    lifecycle: ProcessApplicationLifecycle,
    serviceTaskDelivery: ObjectProvider<SubscribingServiceTaskDelivery>,
    userTaskDelivery: ObjectProvider<RefreshableDelivery>,
    properties: ZenBpmAdapterProperties,
  ): ZenBpmDeliveryLifecycle = ZenBpmDeliveryLifecycle(
    lifecycle,
    // With another strategy a bean of these types is the application's own business.
    if (properties.serviceTasks.deliveryStrategy == ServiceTaskDeliveryStrategy.SUBSCRIPTION) serviceTaskDelivery.getObject() else null,
    if (properties.userTasks.deliveryStrategy == UserTaskDeliveryStrategy.SCHEDULED) {
      ScheduledUserTaskDelivery(userTaskDelivery.getObject(), properties.userTasks.timeBetweenLooks)
    } else null,
    properties.serviceTasks.shutdownGrace,
  )
}
