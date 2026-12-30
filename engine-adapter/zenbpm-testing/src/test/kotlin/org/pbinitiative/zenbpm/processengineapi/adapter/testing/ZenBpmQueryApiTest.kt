/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ConcurrentSubscriptionRepository
import org.pbinitiative.zenbpm.processengineapi.adapter.task.JobEnricher
import org.pbinitiative.zenbpm.processengineapi.adapter.task.OpenUserTasks
import org.pbinitiative.zenbpm.processengineapi.adapter.task.PullUserTaskDelivery
import org.pbinitiative.zenbpm.processengineapi.adapter.task.TaskSnapshots

internal class ZenBpmQueryApiTest {

  /** A query never waits, so it does not ask again either. */
  @Test
  fun `an engine that does not answer fails a query at once`() {
    val ofTheInstance = mapOf(CommonRestrictions.PROCESS_INSTANCE_ID to "1")

    listOf<ZenBpmQueryApi.() -> Any?>({ getProcessInformation("1") }, { findUserTasks(null, ofTheInstance, null) }, { findExternalTasks(null, ofTheInstance, null) }).forEach { query ->
      FakeEngine(503).use { engine ->
        ZenBpmRestClient(ZenBpmClientConfiguration(engine.address, "localhost:1", "query")).use { client ->
          val calls = EngineCommands(client, ZenBpmCommandRetry(), Runnable::run).calls
          val subscriptions = ConcurrentSubscriptionRepository()
          val openTasks = OpenUserTasks(subscriptions)
          val reader = InstanceReader(calls)
          val api = ZenBpmQueryApi(PullUserTaskDelivery(calls, subscriptions, openTasks), reader, TaskFinder(reader, TaskSnapshots(calls, JobEnricher(calls), openTasks), StartedInstances()))

          assertThatThrownBy { api.query() }.isInstanceOf(ZenBpmException.Unavailable::class.java)

          assertThat(engine.requests).hasSize(1)
        }
      }
    }
  }
}
