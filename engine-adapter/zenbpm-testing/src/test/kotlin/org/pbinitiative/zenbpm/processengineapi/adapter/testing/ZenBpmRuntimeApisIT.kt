/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.Correlation
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd
import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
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

  @Test
  fun `an instance rests beside a sub-process that has ended, so nobody waits for it in vain`() {
    processTest {
      val log = logged {
        val process = deployed("event-sub-process")
        val (aside, through) = listOf("aside", "through").map { order ->
          start(process, "order" to order).also { runtime().correlationApi().correlateMessage(CorrelateMessageCmd(process.id, emptyMap<String, Any>(), Correlation.withKey(order))).get() }
        }
        completeTask("${process.id}-aside", aside)
        assertThat(standsAt(aside, "task")).isTrue()
        completeTask(process.id, through)
        assertThat(SharedEngine.state(through)).isEqualTo(ProcessInstanceState.ACTIVE)
        completeTask("${process.id}-aside", through)
        assertThat(SharedEngine.state(through)).isEqualTo(ProcessInstanceState.COMPLETED)

        val nested = deployed("nested-rows")
        val instance = start(nested, "items" to listOf("a", "b"))
        completeTask(nested.id)
        assertThat(SharedEngine.state(instance)).isEqualTo(ProcessInstanceState.ACTIVE)
        completeTask(nested.id)
        assertThat(SharedEngine.state(instance)).isEqualTo(ProcessInstanceState.COMPLETED)
      }

      assertThat(log).doesNotContain("PROCESS-ENGINE-ZENBPM-503")
    }
  }

  @Test
  fun `the variables an event sub-process hands out are there behind the operation that ended it`() {
    processTest {
      val model = TestModel.bpmn("event-sub-process").with(
        """triggeredByEvent="true">""",
        """triggeredByEvent="true"><bpmn:extensionElements><zenbpm:ioMapping><zenbpm:output source="=order" target="taken"/></zenbpm:ioMapping></bpmn:extensionElements>""",
      ).also(::deploy)
      val log = logged {
        repeat(TIMES) {
          val order = "hands-out-$it"
          val instance = start(model, "order" to order)
          runtime().correlationApi().correlateMessage(CorrelateMessageCmd(model.id, emptyMap<String, Any>(), Correlation.withKey(order))).get()
          completeTask("${model.id}-aside", instance)

          assertThat(payloads().getProcessPayload(instance)).describedAs(order).containsEntry("taken", order)
        }
      }

      assertThat(log).doesNotContain("PROCESS-ENGINE-ZENBPM-50")
    }
  }

  @Test
  fun `an instance rests behind an error nobody catches, also when a sub-process ended before it`() {
    processTest {
      val model = TestModel.bpmn("sub-process-outputs")
        .with("""<bpmn:incoming>to-end</bpmn:incoming>""", """<bpmn:incoming>to-end</bpmn:incoming><bpmn:errorEventDefinition id="error-definition" errorRef="error"/>""")
        .with("""<bpmn:process id=""", """<bpmn:error id="error" errorCode="nobody-catches-it"/><bpmn:process id=""")
        .also(::deploy)
      val instance = start(model)

      val log = logged { completeTask(model.id) }

      assertThat(log).doesNotContain("PROCESS-ENGINE-ZENBPM-50")
      assertThat(SharedEngine.client.incidents(instance.toLong()).items).hasSize(1)
    }
  }

  /** Any task of the type, or that of the instance, whose sub-processes the engine keeps as instances of their own. */
  private fun ProcessTestContext.completeTask(type: String, instance: String? = null) {
    val job = SharedEngine.client.jobs(JobFilter(type = type, state = JobState.ACTIVE)).items
      .first { job -> instance == null || instance.toLong() in SharedEngine.client.instance(job.processInstanceKey)!!.let { listOf(it.key, it.parentProcessInstanceKey) } }
    runtime().serviceTaskCompletionApi().completeTask(CompleteTaskCmd("${job.key}", emptyMap())).get()
  }

  private fun job(instance: String) = "${SharedEngine.client.jobs(JobFilter(processInstanceKey = instance.toLong())).items.single().key}"

  private fun standsAt(instance: String, element: String) = SharedEngine.client.instance(instance.toLong())!!.activeElementInstances!!.any { it.elementId == element && it.state == "TokenStateWaiting" }

  private companion object {
    const val TIMES = 15
  }
}
