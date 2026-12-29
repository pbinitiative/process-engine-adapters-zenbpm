/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.InstanceFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.TcpRelay
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class ZenBpmCommandRetryIT {

  @Test
  fun `a completion survives a restart of the engine`() {
    ZenBpmEngineContainer().use { engine ->
      engine.start()
      TcpRelay.to(engine.hostAndPort()).use { relay ->
        ZenBpmRestClient(ZenBpmClientConfiguration("http://${relay.address}", engine.grpcAddress, "retry-it")).use { client ->
          val process = TestModel.bpmn("service-task")
          client.deployProcess(process.content)
          val instance = client.startInstance(process.id).key
          val job = client.jobs(JobFilter(processInstanceKey = instance)).items.single().key
          val failedOnce = CountDownLatch(1)
          val failures = mutableListOf<Throwable>()

          val restart = CompletableFuture.runAsync { engine.restart() }
          // The relay leads to a port nobody listens on from here on, until it is told the new one.
          while (runCatching { client.status() }.isSuccess) Thread.sleep(20)
          val completion = CompletableFuture.runAsync {
            ZenBpmCommandRetry(Duration.ofMinutes(2)).call {
              try {
                client.completeJob(job, mapOf("result" to "ok"))
              } catch (e: ZenBpmException) {
                failures += e
                failedOnce.countDown()
                throw e
              }
            }
          }
          assertThat(failedOnce.await(30, TimeUnit.SECONDS)).isTrue()
          restart.get(2, TimeUnit.MINUTES)
          relay.cut()
          relay.restoreTo(engine.hostAndPort())
          completion.get(2, TimeUnit.MINUTES)

          assertThat(failures).isNotEmpty().allMatch { it is ZenBpmException.Unavailable }
          assertThat(client.job(job)?.state).isEqualTo(JobState.COMPLETED)
          assertThat(client.instance(instance)?.variables).containsEntry("result", "ok")
        }
      }
    }
  }

  /**
   * The engine of the tests is one node, so this cannot show a follower that lags behind. It shows that a read right after a write is
   * found at once here, and prints what it saw.
   */
  @Test
  fun `what was written is found within the deadline`() {
    val engine = ZenBpmEngineContainer.shared()
    ZenBpmRestClient(ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, "read-it")).use { client ->
      val process = TestModel.bpmn("service-task")
      client.deployProcess(process.content)
      val retry = ZenBpmCommandRetry()
      var reads = 0
      var asked = 0
      var longest = Duration.ZERO
      fun <T> find(read: () -> T, found: (T) -> Boolean): T {
        val begin = System.nanoTime()
        asked++
        val answer = retry.readUntil(Duration.ofSeconds(10), { reads++; read() }, found)
        longest = maxOf(longest, Duration.ofNanos(System.nanoTime() - begin))
        assertThat(found(answer)).isTrue()
        return answer
      }

      for (round in 1..ROUNDS) {
        val key = client.startInstance(process.id, businessKey = "${process.id}/$round").key
        find({ client.instance(key) }) { it != null }
        find({ client.instances(InstanceFilter(businessKey = "${process.id}/$round")).items }) { it.size == 1 }
        val job = find({ client.jobs(JobFilter(processInstanceKey = key)).items }) { it.size == 1 }.single().key
        client.setVariables(key, mapOf("round" to round))
        find({ client.instance(key) }) { it?.variables?.get("round") == round }
        client.completeJob(job)
        find({ client.job(job) }) { it?.state == JobState.COMPLETED }
        find({ client.instance(key) }) { it?.state == ProcessInstanceState.COMPLETED }
      }

      println("Reads right after a write: $asked, of which ${reads - asked} had to be made again. The slowest took $longest.")
    }
  }

  private fun ZenBpmEngineContainer.hostAndPort() = restAddress.removePrefix("http://")

  private companion object {
    const val ROUNDS = 100
  }
}
