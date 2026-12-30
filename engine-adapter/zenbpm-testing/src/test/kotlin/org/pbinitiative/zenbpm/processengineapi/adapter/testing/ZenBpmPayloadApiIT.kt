/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.DeletePayloadTaskCmd
import dev.bpmcrafters.processengineapi.task.ChangePayloadModifyTaskCmd.UpdatePayloadTaskCmd
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeout
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Duration

/** What a test reads and changes of the variables. */
internal class ZenBpmPayloadApiIT {

  @Test
  fun `a change of the payload adds and replaces, and can be read when it returns`() {
    processTest {
      val instance = start("service-task", "kept" to 1, "replaced" to "old")

      repeat(20) {
        payloads().updateProcessPayload(instance, mapOf("replaced" to "new-$it", "added" to mapOf("amount" to it, "tags" to listOf("a", 1.5)), "nothing" to null))

        assertThat(payloads().getProcessPayload(instance))
          .isEqualTo(mapOf("kept" to 1, "replaced" to "new-$it", "added" to mapOf("amount" to it, "tags" to listOf("a", 1.5)), "nothing" to null))
      }
      payloads().updateProcessPayload(instance, emptyMap())
      assertThat(payloads().getProcessPayload(instance)).containsEntry("kept", 1)
    }
  }

  @Test
  fun `whatever JSON can say is found again, also where the engine writes a number in another way`() {
    data class Order(val id: String, val amount: Long)
    processTest {
      val instance = start("service-task")

      assertTimeout(Duration.ofSeconds(1)) { payloads().updateProcessPayload(instance, mapOf("order" to Order("a", 5), "whole" to 5.0)) }
      assertThat(payloads().getProcessPayload(instance)["order"]).isEqualTo(mapOf("id" to "a", "amount" to 5))
      listOf(
        9007199254740993, Long.MAX_VALUE, BigDecimal("0.12345678901234567890123"), BigInteger.TEN.pow(40), 1e308, Double.MIN_VALUE, -0.0, 0.1f, 1.0E-7,
        "", " a\n\t\u0001\"\\ü€😀", emptyList<Any>(), emptyMap<String, Any>(), listOf(null, listOf(1, "a", true)), mapOf("a b" to null, "" to 1), false,
      ).forEach { value -> assertTimeout(Duration.ofSeconds(1), "$value") { payloads().updateProcessPayload(instance, mapOf("value" to value)) } }
    }
  }

  @Test
  fun `an instance that is not there, one that has ended, and what is no id are failures`() {
    processTest {
      val ended = start("service-task")
      SharedEngine.requests.cancel(ended.toLong())

      assertThatThrownBy { payloads().updateProcessPayload(ended, mapOf("a" to 1)) }.isInstanceOf(ZenBpmException::class.java)
      assertThatThrownBy { payloads().updateProcessPayload("1", mapOf("a" to 1)) }.isInstanceOf(ZenBpmException::class.java)
      assertThatThrownBy { payloads().getProcessPayload("1") }.isInstanceOf(NoSuchElementException::class.java).hasMessageContaining("process instance 1")
      assertThatThrownBy { payloads().getTaskPayload("1") }.isInstanceOf(NoSuchElementException::class.java).hasMessageContaining("task 1")
      assertThatThrownBy { payloads().getProcessPayload("order") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("'order'")
      assertThatThrownBy { payloads().getTaskPayload("order") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("'order'")
    }
  }

  @Test
  fun `the payload of a user task is as its handler would get it now, with its mapped inputs and what was changed since`() {
    processTest {
      val instance = start("user-task", "clerk" to "ann", "amount" to 2, "obsolete" to true)
      val task = userTask(instance)
      assertThat(payloads().getTaskPayload(task)).isEqualTo(mapOf("clerk" to "ann", "amount" to 2, "obsolete" to true, "tenfold" to 20))

      runtime().userTaskModificationApi().update(UpdatePayloadTaskCmd(task, mapOf("amount" to 3))).get()
      runtime().userTaskModificationApi().update(DeletePayloadTaskCmd(task, listOf("obsolete"))).get()

      // Looks that do not list the task must not bring the deleted variable back.
      repeat(5) { query().findUserTasks(null, emptyMap(), null) }
      assertThat(payloads().getTaskPayload(task)).isEqualTo(mapOf("clerk" to "ann", "amount" to 3, "tenfold" to 20))
      payloads().updateProcessPayload(instance, mapOf("obsolete" to "again"))
      assertThat(payloads().getTaskPayload(task)).containsEntry("obsolete", "again")
    }
  }

  @Test
  fun `each task of a multi-instance element has its own item, and an external task what its worker gets`() {
    processTest {
      val perItem = start("user-task-per-item", "items" to listOf("a", "b"), "customer" to "c")
      eventually { userTasks().size == 2 }
      assertThat(userTasks().map { payloads().getTaskPayload(it.taskId)["item"] }).containsExactlyInAnyOrder("a", "b")

      start("service-task", "amount" to 7)
      val external = assertions().externalTaskIsSelected(null, emptyMap(), null)
      assertThat(payloads().getTaskPayload(external.taskId)).isEqualTo(mapOf("amount" to 7))
      assertThat(payloads().getProcessPayload(perItem)).containsEntry("customer", "c")
    }
  }

  private fun ProcessTestContext.userTasks() = query().findUserTasks(null, emptyMap(), null)

  private fun ProcessTestContext.userTask(instance: String) = assertions().processWaitsInUserTask(instance, "task", emptyMap(), null).taskId
}
