/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration

/** The job stream over a relay that breaks its connection, with the pinned engine behind it. */
internal class ZenBpmJobStreamReconnectIT {

  private val jobs = ReceivedJobs()

  @Test
  fun `jobs arrive again after the engine was restarted`() {
    ZenBpmEngineContainer().use { engine ->
      engine.start()
      TcpRelay.to(engine.grpcAddress).use { relay ->
        stream(relay).use { stream ->
          val process = TestModel.bpmn("service-task")
          val before = client(engine).use { client ->
            client.deployProcess(process.content)
            client.startInstance(process.id).key
          }
          stream.subscribe(process.id, Duration.ofMinutes(5), 10)
          stream.open(jobs)
          val first = jobs.awaitDelivery(before)

          relay.cut()
          engine.restart()
          eventually { stream.state is JobStreamState.Down }
          relay.restoreTo(engine.grpcAddress)

          client(engine).use { client ->
            val after = client.startInstance(process.id).key
            client.completeJob(jobs.awaitDelivery(after).key)
            // The locks were in the engine's memory, so the job from before comes again.
            val second = jobs.awaitDelivery(before, 2)
            assertThat(second.key).isEqualTo(first.key)
            assertThat(second.attempt).isEqualTo(first.attempt)
            assertThat(checkNotNull(second.deliveryToken)).isGreaterThan(first.deliveryToken)
          }
          assertThat(stream.state).isEqualTo(JobStreamState.Connected)
        }
      }
    }
  }

  @Test
  fun `an open job is delivered again at once when the connection broke, with a new token and the same attempt`() {
    val engine = ZenBpmEngineContainer.shared()
    val lock = Duration.ofMinutes(5)
    TcpRelay.to(engine.grpcAddress).use { relay ->
      client(engine).use { client ->
        stream(relay).use { stream ->
          val process = TestModel.bpmn("service-task")
          client.deployProcess(process.content)
          stream.subscribe(process.id, lock, 10)
          stream.open(jobs)
          val instance = client.startInstance(process.id).key
          val first = jobs.awaitDelivery(instance)

          relay.cut()
          relay.restoreTo(engine.grpcAddress)

          val second = jobs.awaitDelivery(instance, 2)
          println("The job came again ${Duration.between(first.receivedAt, second.receivedAt)} after its first delivery, whose lock was to last $lock.")
          assertThat(second.key).isEqualTo(first.key)
          assertThat(second.attempt).isEqualTo(first.attempt).isEqualTo(1)
          assertThat(second.retries).isEqualTo(first.retries)
          assertThat(checkNotNull(second.deliveryToken)).isGreaterThan(first.deliveryToken)
          assertThat(second.receivedAt).isBefore(first.lockUntil.minus(lock.dividedBy(2)))
          client.completeJob(second.key)
          assertThat(client.job(second.key)?.state).isEqualTo(JobState.COMPLETED)
        }
      }
    }
  }

  private fun client(engine: ZenBpmEngineContainer) = ZenBpmRestClient(ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, "rest"))

  private fun stream(relay: TcpRelay) = ZenBpmJobStream(ZenBpmClientConfiguration("http://localhost:1", relay.address, "reconnect-it"))
}
