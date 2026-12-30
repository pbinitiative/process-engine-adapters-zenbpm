/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.Page
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** A mocked client with the user tasks a test puts on its pages, for what no engine does when a test wants it to. */
internal class ListedTasks : AutoCloseable {

  private val executor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()

  /** The pages of each list. */
  @Volatile
  var pages: List<List<JobRef>> = listOf(emptyList())

  /** What is answered to a page, for a test that wants a failure or has something happen meanwhile. */
  @Volatile
  var list: (JobFilter, Int) -> List<JobRef> = { _, page -> pages[page - 1] }

  @Volatile
  var job: (Long) -> JobRef? = { key -> pages.flatten().firstOrNull { it.key == key } }

  @Volatile
  var instance: (Long) -> ProcessInstanceRef? = { DeliveryUnderTest.instanceRef(it) }

  /** The requests in their order, as `list 1`, `job 7` and so on. */
  val requests: MutableList<String> = CopyOnWriteArrayList()

  val client = mock<ZenBpmRestClient> {
    on { jobs(any(), any(), any()) } doAnswer {
      val page = it.getArgument<Int>(1)
      requests += "list $page"
      Page(list(it.getArgument(0), page), 0, last = page >= pages.size)
    }
    on { job(any()) } doAnswer { requests += "job ${it.arguments[0]}"; job(it.getArgument(0)) }
    on { instance(any()) } doAnswer { requests += "instance ${it.arguments[0]}"; instance(it.getArgument(0)) }
  }

  val commands = EngineCommands(client, ZenBpmCommandRetry(Duration.ofMillis(300)), executor)

  override fun close() {
    executor.shutdownNow()
  }

  companion object {

    fun userTask(
      key: Long, assignee: String? = null, element: String = "task", instance: Long = key + 1000, state: JobState = JobState.ACTIVE, variables: Map<String, Any?> = emptyMap(),
      elementType: String = "USER_TASK",
    ) = JobRef(key, "user-task-type", state, element, elementType, 9, instance, Instant.EPOCH, variables, assignee = assignee)

    fun unavailable() = ZenBpmException.Unavailable("got no answer", "GET", "/v1/jobs", null)

    fun refused(status: Int = 500, path: String = "/v1/process-instances/1") = ZenBpmException.Permanent("was answered with $status", "GET", path, status)
  }
}
