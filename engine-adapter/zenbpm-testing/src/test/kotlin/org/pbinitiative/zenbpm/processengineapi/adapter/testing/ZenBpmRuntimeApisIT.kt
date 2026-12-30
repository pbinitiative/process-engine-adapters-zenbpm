/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import java.time.Duration

/**
 * What an operation set off is there when it returns. The engine answers before the sub-processes and the called processes have run, so without a wait each of these fails now and then. They are
 * repeated for that reason.
 */
internal class ZenBpmRuntimeApisIT {

  @Test
  fun `behind a start the tasks in the processes that were called two calls down are there`() {
    processTest {
      val innermost = deployed("service-task")
      val middle = TestModel.bpmn("has-child-processes").with("called-process", innermost.id).also(::deploy)
      val outer = TestModel.bpmn("has-child-processes").with("called-process", middle.id).also(::deploy)

      repeat(TIMES) {
        val instance = start(outer)

        assertThat(query().findExternalTasks(innermost.id, emptyMap(), null)).describedAs("attempt $it").hasSize(1)
        assertThat(query().findExternalTasks(null, emptyMap(), null)).describedAs("attempt $it").hasSize(3)
        SharedEngine.requests.cancel(instance.toLong())
      }
    }
  }

  @Test
  fun `behind a start, a completion and a message the instance has gone on through its sub-processes`() {
    processTest {
      val process = deployed("goes-on-alone")
      val steps = mapOf<String, (String, String) -> Unit>(
        "none" to { _, _ -> },
        "service" to { instance, _ -> runtime().serviceTaskCompletionApi().completeTask(CompleteTaskCmd(job(instance), emptyMap())).get() },
        "user" to { instance, _ -> runtime().userTaskCompletionApi().completeTask(CompleteTaskCmd(job(instance), emptyMap())).get() },
        "message" to { _, order -> runtime().correlationApi().correlateMessage(CorrelateMessageCmd(process.id, emptyMap<String, Any>(), Correlation.withKey(order))).get() },
      )
      steps.forEach { (first, step) ->
        val reached = (1..TIMES).count {
          val instance = start(process, "first" to first, "order" to "$first-$it")
          step(instance, "$first-$it")
          standsAt(instance, "wait")
        }

        assertThat(reached).describedAs(first).isEqualTo(TIMES)
      }
    }
  }

  @Test
  fun `the time that passes moves the timer of an instance that was still on its way to it`() {
    processTest {
      val process = deployed("goes-on-alone")

      val moved = (1..TIMES).count {
        val instance = start(process, "first" to "service", "order" to "")
        // Past the module, as a worker of an application under test does it.
        SharedEngine.client.completeJob(job(instance).toLong())
        capabilities().timePasses(Duration.ofMinutes(5))
        standsAt(instance, "task")
      }

      assertThat(moved).isEqualTo(TIMES)
    }
  }

  private fun job(instance: String) = "${SharedEngine.client.jobs(JobFilter(processInstanceKey = instance.toLong())).items.single().key}"

  private fun standsAt(instance: String, element: String) = SharedEngine.client.instance(instance.toLong())!!.activeElementInstances!!.any { it.elementId == element && it.state == "TokenStateWaiting" }

  private companion object {
    const val TIMES = 15
  }
}
