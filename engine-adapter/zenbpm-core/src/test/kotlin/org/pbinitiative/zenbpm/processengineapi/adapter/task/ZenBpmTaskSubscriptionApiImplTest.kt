/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskExecutionCleanup
import dev.bpmcrafters.processengineapi.task.TaskExecutionObserver
import dev.bpmcrafters.processengineapi.task.TaskHandler
import dev.bpmcrafters.processengineapi.task.TaskInformation
import dev.bpmcrafters.processengineapi.task.TaskSubscription
import dev.bpmcrafters.processengineapi.task.TaskTerminationHandler
import dev.bpmcrafters.processengineapi.task.TaskType
import dev.bpmcrafters.processengineapi.task.UnsubscribeFromTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

internal class ZenBpmTaskSubscriptionApiImplTest {

  private val repository = ConcurrentSubscriptionRepository()
  private val told = mutableListOf<Pair<String?, Int>>()
  private val listener = TaskSubscriptionListener { told += it.taskDescriptionKey to repository.getTaskSubscriptions().size }
  private val api = ZenBpmTaskSubscriptionApiImpl(repository, listOf(listener), setOf("user-task-type", "approval"))

  @ParameterizedTest
  @CsvSource(
    "processInstanceId, 1", "processDefinitionId, 1", "processDefinitionKey, order", "businessKey, 42", "activityId, task", "activityInstanceId, 1",
    "executionId, 1", "workerLockDurationInMilliseconds, 1", "tenantId, tenant", "withoutTenantId, true",
  )
  fun `each supported restriction is accepted`(key: String, value: String) {
    val subscription = subscribe(restrictions = mapOf(key to value))

    assertThat(repository.getTaskSubscriptions()).containsExactly(subscription as TaskSubscriptionHandle)
    assertThat(subscription.restrictions).isEqualTo(mapOf(key to value))
  }

  @Test
  fun `the restrictions the adapter names are the ones it accepts`() {
    assertThat(api.getSupportedRestrictions()).containsExactlyInAnyOrder(
      "processInstanceId", "processDefinitionId", "processDefinitionKey", "businessKey", "activityId", "activityInstanceId",
      "executionId", "workerLockDurationInMilliseconds", "tenantId", "withoutTenantId",
    )
  }

  @ParameterizedTest
  @ValueSource(strings = ["correlationKey", "messageId", "processDefinitionVersionTag", "somethingElse"])
  fun `a restriction the adapter does not know is refused by the call`(key: String) {
    refused(key) { subscribe(restrictions = mapOf(key to "1")) }
  }

  @Test
  fun `a tenant and its absence together are refused`() {
    refused("mutually exclusive") { subscribe(restrictions = mapOf(CommonRestrictions.TENANT_ID to "a", CommonRestrictions.WITHOUT_TENANT_ID to "true")) }
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = ["", "  "])
  fun `a subscription without a job type is refused`(jobType: String?) {
    refused("job type") { subscribe(jobType) }
  }

  @ParameterizedTest
  @ValueSource(strings = ["user-task-type", "approval"])
  fun `a subscription for a job type of user tasks is refused`(jobType: String) {
    refused("'$jobType' is one of user tasks") { subscribe(jobType) }
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "0", "-1", "1.5", "PT5M", "9223372036854775808"])
  fun `a lock duration that is no positive number is refused`(duration: String) {
    refused("workerLockDurationInMilliseconds", "'$duration'") {
      subscribe(restrictions = mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to duration))
    }
  }

  @Test
  fun `a lock duration is read, and lowered to one that can be counted with`() {
    fun read(value: String) = workerLockDuration(mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to value))

    assertThat(read("1500")).isEqualTo(Duration.ofMillis(1500))
    assertThat(read("${Long.MAX_VALUE}")).isEqualTo(Duration.ofDays(365))
    assertThat(workerLockDuration(emptyMap())).isNull()
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = ["approve"])
  fun `user tasks are subscribed to by the id of their element, or all of them`(elementId: String?) {
    listOf(UserTaskDeliveryStrategy.SCHEDULED, UserTaskDeliveryStrategy.CUSTOM).forEach {
      ZenBpmTaskSubscriptionApiImpl(repository, userTaskDeliveryStrategy = it).subscribeForTask(command(elementId, type = TaskType.USER)).get()
    }

    assertThat(repository.getTaskSubscriptions().map { it.taskType to it.taskDescriptionKey }).containsExactly(TaskType.USER to elementId, TaskType.USER to elementId)
  }

  @Test
  fun `user tasks are refused where their delivery is switched off, and service tasks are not`() {
    val api = ZenBpmTaskSubscriptionApiImpl(repository, listOf(listener), userTaskDeliveryStrategy = UserTaskDeliveryStrategy.DISABLED)

    assertThatThrownBy { api.subscribeForTask(command("approve", type = TaskType.USER)) }
      .isInstanceOf(UnsupportedOperationException::class.java).hasMessageContainingAll(UserTaskDeliveryStrategy.PROPERTY, "DISABLED")
    assertThat(repository.getTaskSubscriptions()).isEmpty()
    assertThat(told).isEmpty()
    assertThat(api.subscribeForTask(command("charge")).get()).isNotNull
  }

  @Test
  fun `a subscription for user tasks that could receive none is refused`() {
    refused("taskDescriptionKey", "blank") { subscribe(" ", type = TaskType.USER) }
    refused("workerLockDurationInMilliseconds", "'0'") {
      subscribe("approve", mapOf(CommonRestrictions.WORKER_LOCK_DURATION_IN_MILLISECONDS to "0"), TaskType.USER)
    }
    refused("somethingElse") { subscribe("approve", mapOf("somethingElse" to "1"), TaskType.USER) }
  }

  @Test
  fun `the deliveries are told of a subscription after the repository has it, and of its end after it is gone`() {
    val subscription = subscribe("charge")
    api.unsubscribe(UnsubscribeFromTaskCmd(subscription)).get()

    assertThat(told).containsExactly("charge" to 1, "charge" to 0)
  }

  @Test
  fun `a subscription keeps what it was made with`() {
    val restrictions = mutableMapOf(CommonRestrictions.ACTIVITY_ID to "task")
    val payload = mutableSetOf("a")
    val subscription = api.subscribeForTask(SubscribeForTaskCmd(restrictions, TaskType.EXTERNAL, "charge", payload, NOTHING, NO_TERMINATION)).get() as TaskSubscriptionHandle

    restrictions.clear()
    payload.clear()

    assertThat(subscription.restrictions).isEqualTo(mapOf(CommonRestrictions.ACTIVITY_ID to "task"))
    assertThat(subscription.payloadDescription).containsExactly("a")
  }

  @Test
  fun `an observer is told of a delivery and of its end`() {
    val seen = mutableListOf<String>()
    val observer = object : TaskExecutionObserver {
      override fun onStart(task: TaskInformation, taskType: TaskType): TaskExecutionCleanup {
        seen += "start ${task.taskId} $taskType"
        return TaskExecutionCleanup { seen += "cleanup" }
      }

      override fun onTermination(task: TaskInformation, taskType: TaskType) {
        seen += "end ${task.taskId} $taskType"
      }
    }
    val observed = ZenBpmTaskSubscriptionApiImpl(repository, observers = listOf(observer))
    observed.subscribeForTask(SubscribeForTaskCmd(emptyMap(), TaskType.EXTERNAL, "charge", null, TaskHandler { _, _ -> seen += "handler" }, NO_TERMINATION))
    val subscription = repository.getTaskSubscriptions().single()

    subscription.action.accept(TaskInformation("1", emptyMap()), emptyMap())
    subscription.termination.accept(TaskInformation("1", emptyMap()))

    assertThat(seen).containsExactly("start 1 EXTERNAL", "handler", "cleanup", "end 1 EXTERNAL")
  }

  private fun refused(vararg text: String, subscribe: () -> Unit) {
    assertThatIllegalArgumentException().isThrownBy { subscribe() }.withMessageContainingAll(*text)
    assertThat(repository.getTaskSubscriptions()).isEmpty()
    assertThat(told).isEmpty()
  }

  private fun subscribe(jobType: String? = "charge", restrictions: Map<String, String> = emptyMap(), type: TaskType = TaskType.EXTERNAL): TaskSubscription =
    api.subscribeForTask(command(jobType, restrictions, type)).get()

  private fun command(key: String?, restrictions: Map<String, String> = emptyMap(), type: TaskType = TaskType.EXTERNAL) =
    SubscribeForTaskCmd(restrictions, type, key, null, NOTHING, NO_TERMINATION)

  private companion object {
    val NOTHING = TaskHandler { _, _ -> }
    val NO_TERMINATION = TaskTerminationHandler { }
  }
}
