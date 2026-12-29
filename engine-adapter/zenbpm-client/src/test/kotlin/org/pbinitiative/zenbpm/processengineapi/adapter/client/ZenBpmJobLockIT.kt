/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFailure
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.EngineRequests
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The lock of a delivered job: who holds it, and what extends it. */
internal class ZenBpmJobLockIT {

  private class StreamClient(val id: String, val stream: ZenBpmJobStream, val jobs: ReceivedJobs)

  private val engine = ZenBpmEngineContainer.shared()
  private val client = ZenBpmRestClient(configuration("rest"))
  private val streams = mutableListOf<ZenBpmJobStream>()
  private val process = TestModel.bpmn("service-task").also { client.deployProcess(it.content) }
  private val short = Duration.ofSeconds(3)
  private val long = Duration.ofMinutes(5)

  @AfterEach
  fun close() {
    streams.forEach { it.close() }
    client.close()
  }

  @Test
  fun `a job whose lock was extended is not delivered to a second client when the first lock is over`() {
    val first = connect()
    val second = connect()
    first.stream.subscribe(process.id, short, 10)
    val extended = first.jobs.awaitDelivery(start())
    val lockUntil = client.extendLock(extended.key, long, first.id, extended.token())
    // Delivered after the other one, so its lock ends after the other one's would have.
    val lapsing = first.jobs.awaitDelivery(start())
    first.stream.unsubscribe(process.id)
    second.stream.subscribe(process.id, long, 10)

    second.jobs.awaitDelivery(lapsing.processInstanceKey)

    assertThat(lapsing.lockUntil).isAfterOrEqualTo(extended.lockUntil)
    assertThat(lockUntil).isAfter(extended.lockUntil.plus(long.dividedBy(2)))
    assertThat(second.jobs.of(extended.processInstanceKey)).isEmpty()
    // Still the delivery of the first client.
    assertThat(client.job(extended.key)?.deliveryToken).isEqualTo(extended.deliveryToken)
  }

  @Test
  fun `a job whose lock lapsed goes to a second client, and the first one cannot extend it any more`() {
    val first = connect()
    val second = connect()
    first.stream.subscribe(process.id, short, 10)
    val lost = first.jobs.awaitDelivery(start())
    first.stream.unsubscribe(process.id)
    second.stream.subscribe(process.id, long, 10)

    val taken = second.jobs.awaitDelivery(lost.processInstanceKey)

    assertLockLost { client.extendLock(lost.key, long, first.id, lost.token()) }
    assertThat(taken.token()).isGreaterThan(lost.token())
    assertThat(taken.attempt).isEqualTo(lost.attempt)
    client.extendLock(taken.key, long, second.id, taken.token())
  }

  @Test
  fun `the token of an earlier delivery to the same client extends nothing, and the new one does`() {
    val worker = connect()
    worker.stream.subscribe(process.id, short, 10)
    val instance = start()
    val old = worker.jobs.awaitDelivery(instance)
    // The lock of the next delivery is long, so that it does not lapse before the test asks.
    worker.stream.subscribe(process.id, long, 10)

    val new = worker.jobs.awaitDelivery(instance, 2)

    assertLockLost { client.extendLock(old.key, long, worker.id, old.token()) }
    assertThat(client.extendLock(new.key, long.multipliedBy(2), worker.id, new.token())).isAfter(new.lockUntil)
  }

  @Test
  fun `the lock of a job whose instance was cancelled can still be extended, and the job counts against the cap meanwhile`() {
    val worker = connect()
    val marker = TestModel.bpmn("service-task").also { client.deployProcess(it.content) }
    worker.stream.subscribe(process.id, long, 1)
    worker.stream.subscribe(marker.id, long, 1)
    val job = worker.jobs.awaitDelivery(start())

    EngineRequests(engine.restAddress).cancel(job.processInstanceKey)

    assertThat(client.job(job.key)?.state).isEqualTo(JobState.TERMINATED)
    assertThat(client.extendLock(job.key, long.multipliedBy(2), worker.id, job.token())).isAfter(job.lockUntil)
    val next = start()
    // A job that came later and is delivered shows that the engine passed over the one of the full type.
    worker.jobs.awaitDelivery(client.startInstance(marker.id).key)
    assertThat(worker.jobs.of(next)).isEmpty()
    worker.stream.subscribe(process.id, long, 2)
    worker.jobs.awaitDelivery(next)
  }

  @Test
  fun `a job that was never delivered has no lock, and one the engine does not know is gone`() {
    val instance = start()
    val job = client.jobs(JobFilter(processInstanceKey = instance)).items.single()

    assertLockLost { client.extendLock(job.key, long, "nobody", 1) }
    assertThatThrownBy { client.extendLock(1, long, "nobody", 1) }.isInstanceOf(ZenBpmException.Gone::class.java)
  }

  @Test
  fun `the engine takes the duration as it is sent, a fraction rounded up`() {
    val worker = connect()
    worker.stream.subscribe(process.id, short, 10)
    val job = worker.jobs.awaitDelivery(start())

    val before = Instant.now()
    val lockUntil = client.extendLock(job.key, Duration.ofMillis(600_001), worker.id, job.token())

    assertThat(lockUntil).isBetween(before.plusSeconds(601 - 60), before.plusSeconds(601 + 60))
  }

  @Test
  fun `a failure that names its delivery is recorded once and frees the job`() {
    val worker = connect()
    worker.stream.subscribe(process.id, long, 10)
    val instance = start()
    val first = worker.jobs.awaitDelivery(instance)
    val failure = JobFailure(message = "not now", retryBackoff = Duration.ZERO, clientId = worker.id, deliveryToken = first.token())

    client.failJob(first.key, failure)
    client.failJob(first.key, failure)

    val second = worker.jobs.awaitDelivery(instance, 2)
    assertThat(second.attempt).isEqualTo(2)
    assertThat(second.retries).isEqualTo(first.retries - 1)
    assertLockLost { client.extendLock(first.key, long, worker.id, first.token()) }
  }

  @Test
  fun `the delivery token alone frees the job as well, and without a client id or token the lock stands`() {
    val worker = connect()
    worker.stream.subscribe(process.id, long, 10)
    val withToken = start()
    val withClient = start()
    val withNeither = start()
    fun fail(instance: Long, change: JobFailure.(WaitingJobRef) -> JobFailure) = worker.jobs.awaitDelivery(instance).let { job ->
      client.failJob(job.key, JobFailure(retryBackoff = Duration.ZERO).change(job))
    }

    fail(withNeither) { this }
    fail(withToken) { copy(deliveryToken = it.token()) }
    fail(withClient) { copy(clientId = worker.id) }

    worker.jobs.awaitDelivery(withToken, 2)
    worker.jobs.awaitDelivery(withClient, 2)
    assertThat(worker.jobs.of(withNeither)).hasSize(1)
  }

  @Test
  fun `a failure of a delivery that was superseded changes nothing and says that it is gone, though the job is active`() {
    val worker = connect()
    worker.stream.subscribe(process.id, short, 10)
    val instance = start()
    val old = worker.jobs.awaitDelivery(instance)
    worker.stream.subscribe(process.id, long, 10)
    val new = worker.jobs.awaitDelivery(instance, 2)

    assertThatThrownBy { client.failJob(old.key, JobFailure(clientId = worker.id, deliveryToken = old.token())) }
      .isInstanceOf(ZenBpmException.Gone::class.java)

    assertThat(client.job(new.key)?.state).isEqualTo(JobState.ACTIVE)
    assertThat(client.job(new.key)?.retries).isEqualTo(old.retries)
  }

  private fun assertLockLost(extension: () -> Unit) {
    val failure = runCatching(extension).exceptionOrNull()

    assertThat(failure).isInstanceOf(ZenBpmException.LockLost::class.java)
    assertThat((failure as ZenBpmException).status).isEqualTo(409)
  }

  private fun WaitingJobRef.token() = checkNotNull(deliveryToken)

  private fun start() = client.startInstance(process.id).key

  private fun connect(): StreamClient {
    val id = UUID.randomUUID().toString()
    val jobs = ReceivedJobs()
    val stream = ZenBpmJobStream(configuration(id)).also {
      streams += it
      it.open(jobs)
    }
    return StreamClient(id, stream, jobs)
  }

  private fun configuration(clientId: String) = ZenBpmClientConfiguration(engine.restAddress, engine.grpcAddress, clientId)
}
