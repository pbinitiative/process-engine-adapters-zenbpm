/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The job stream against the pinned engine. */
internal class ZenBpmJobStreamIT {

  private val engine = ZenBpmEngineContainer.shared()
  private val client = ZenBpmRestClient(configuration("rest"))
  private val streams = mutableListOf<ZenBpmJobStream>()
  private val lock = Duration.ofMinutes(5)

  @AfterEach
  fun close() {
    streams.forEach { it.close() }
    client.close()
  }

  @Test
  fun `a job arrives with everything the engine says about it`() {
    val process = deploy()
    val jobs = ReceivedJobs()
    open(jobs).subscribe(process.id, lock, 10)

    val instance = client.startInstance(process.id, mapOf("order" to 4711, "note" to null, "items" to listOf("ä")))

    val job = jobs.awaitDelivery(instance.key)
    assertThat(job.type).isEqualTo(process.id)
    assertThat(job.elementId).isEqualTo("task")
    assertThat(job.elementType).isEqualTo("SERVICE_TASK")
    assertThat(job.listenerEventType).isNull()
    assertThat(job.inputVariables).isEqualTo(mapOf("order" to 4711, "note" to null, "items" to listOf("ä")))
    assertThat(job.headers).isEqualTo(mapOf("url" to "https://example.com/charge"))
    assertThat(job.retries).isEqualTo(3)
    assertThat(job.attempt).isEqualTo(1)
    assertThat(job.deliveryToken).isPositive()
    assertThat(Duration.between(job.createdAt, job.receivedAt).abs()).isLessThan(Duration.ofMinutes(1))
    assertThat(Duration.between(Instant.now(), job.lockUntil)).isBetween(lock.minusMinutes(1), lock.plusMinutes(1))
    assertThat(client.job(job.key)?.deliveryToken).isEqualTo(job.deliveryToken)

    client.completeJob(job.key)
    assertThat(client.job(job.key)?.state).isEqualTo(JobState.COMPLETED)
  }

  @Test
  fun `a subscription is sent at once, and a job of another type does not arrive`() {
    val subscribed = deploy()
    val other = deploy()
    val jobs = ReceivedJobs()
    val stream = open(jobs)
    eventually { stream.state == JobStreamState.Connected }
    val waiting = client.startInstance(other.id).key
    val instance = client.startInstance(subscribed.id).key

    stream.subscribe(subscribed.id, lock, 10)
    jobs.awaitDelivery(instance)
    assertThat(jobs.of(waiting)).isEmpty()

    // The other job was there to be had all the time.
    stream.subscribe(other.id, lock, 10)
    jobs.awaitDelivery(waiting)
  }

  @Test
  fun `subscribing again replaces the cap, and the jobs already here stay`() {
    val process = deploy()
    val other = deploy()
    val jobs = ReceivedJobs()
    val stream = open(jobs)
    stream.subscribe(process.id, lock, 1)
    stream.subscribe(other.id, lock, 1)
    val instances = List(2) { client.startInstance(process.id).key }
    eventually { jobs.all.isNotEmpty() }
    // A job that came later and is delivered shows that the engine passed over the second one.
    jobs.awaitDelivery(client.startInstance(other.id).key)
    val first = jobs.all.single { it.type == process.id }

    stream.subscribe(process.id, lock, 2)

    val second = jobs.awaitDelivery(instances.single { it != first.processInstanceKey })
    assertThat(jobs.all.filter { it.type == process.id }).containsExactly(first, second)
    assertThat(client.job(first.key)?.deliveryToken).isEqualTo(first.deliveryToken)
  }

  @Test
  fun `subscribing again replaces the lock duration of the next jobs`() {
    val process = deploy()
    val jobs = ReceivedJobs()
    val stream = open(jobs)
    stream.subscribe(process.id, lock, 10)
    jobs.awaitDelivery(client.startInstance(process.id).key)

    stream.subscribe(process.id, lock.multipliedBy(4), 10)

    // A job on its way may still have the old one.
    eventually {
      val job = jobs.awaitDelivery(client.startInstance(process.id).key)
      Duration.between(job.receivedAt, job.lockUntil) > lock.multipliedBy(3)
    }
  }

  @Test
  fun `no job arrives any more once an unsubscription took effect`() {
    val process = deploy()
    val jobs = ReceivedJobs()
    val stream = open(jobs)
    stream.subscribe(process.id, lock, 100)
    jobs.awaitDelivery(client.startInstance(process.id).key)

    stream.unsubscribe(process.id)

    // Some may still come until the engine has read it. From then on another client gets every job.
    val others = ReceivedJobs()
    open(others).subscribe(process.id, lock, 1000)
    eventually {
      val instances = List(10) { client.startInstance(process.id).key }
      instances.forEach { key -> eventually { others.of(key).isNotEmpty() || jobs.of(key).isNotEmpty() } }
      instances.all { jobs.of(it).isEmpty() }
    }
  }

  @Test
  fun `a second stream with the same client id is refused until the first one is gone`() {
    val id = "same-${UUID.randomUUID()}"
    val first = open(ReceivedJobs(), id)
    eventually { first.state == JobStreamState.Connected }

    val second = open(ReceivedJobs(), id)

    eventually { (second.state as? JobStreamState.Down)?.attempts == 2 }
    assertThat((second.state as JobStreamState.Down).reason).startsWith("UNKNOWN: ")
    assertThat(first.state).isEqualTo(JobStreamState.Connected)

    first.close()
    eventually { second.state == JobStreamState.Connected }
  }

  private fun deploy() = TestModel.bpmn("service-task").also { client.deployProcess(it.content) }

  private fun open(jobs: ReceivedJobs, clientId: String = UUID.randomUUID().toString()) =
    ZenBpmJobStream(configuration(clientId)).also {
      streams += it
      it.open(jobs)
    }

  private fun configuration(clientId: String) = ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, clientId)
}
