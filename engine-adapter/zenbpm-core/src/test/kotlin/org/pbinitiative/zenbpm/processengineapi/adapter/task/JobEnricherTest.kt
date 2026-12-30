/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.instanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.task.DeliveryUnderTest.Companion.unavailable
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class JobEnricherTest {

  private val client = mock<ZenBpmRestClient>()
  private val calls = EngineCommands(client, ZenBpmCommandRetry()) { it.run() }.calls
  private val enricher = JobEnricher(calls, 3, Duration.ofMillis(500))

  @Test
  fun `ten jobs of one instance that arrive together cost one read`() {
    val asking = CountDownLatch(10)
    whenever(client.instance(1)).doAnswer {
      asking.await()
      Thread.sleep(100)
      instanceRef(1)
    }

    val found = Executors.newFixedThreadPool(10).use { threads ->
      (1..10).map {
        threads.submit(Callable {
          asking.countDown()
          enricher.owningInstance(1)
        })
      }.map { it.get() }
    }

    assertThat(found.map { it.key }).containsOnly(1).hasSize(10)
    verify(client).instance(1)
  }

  @Test
  fun `a job in a sub-process of a multi-instance body belongs to the instance around both`() {
    whenever(client.instance(1)).doReturn(instanceRef(1, ProcessType.SUBPROCESS, parent = 2))
    whenever(client.instance(2)).doReturn(instanceRef(2, ProcessType.MULTI_INSTANCE, parent = 3))
    whenever(client.instance(3)).doReturn(instanceRef(3))

    repeat(2) { assertThat(enricher.owningInstance(1).key).isEqualTo(3) }

    verify(client, times(3)).instance(any())
  }

  @ParameterizedTest
  @EnumSource(names = ["CALL_ACTIVITY", "UNKNOWN", "DEFAULT"])
  fun `a called process is an instance of its own, and so is one of an unknown type`(type: ProcessType) {
    whenever(client.instance(1)).doReturn(instanceRef(1, type, parent = 2))

    assertThat(enricher.owningInstance(1).key).isEqualTo(1)
  }

  @Test
  fun `an instance a node has not seen yet is looked for again`() {
    whenever(client.instance(1)).doReturn(null, null, instanceRef(1))

    assertThat(enricher.owningInstance(1).key).isEqualTo(1)
  }

  @Test
  fun `a read that failed or found nothing is not remembered`() {
    whenever(client.instance(1)).doThrow(ZenBpmException.Permanent("no", "GET", "/", 500)).doReturn(null)
    assertThatThrownBy { enricher.owningInstance(1) }.isInstanceOf(ZenBpmException.Permanent::class.java)
    assertThatThrownBy { enricher.owningInstance(1) }.isInstanceOf(NoSuchElementException::class.java)
    whenever(client.instance(1)).doReturn(instanceRef(1))

    assertThat(enricher.owningInstance(1).key).isEqualTo(1)
  }

  @Test
  fun `jobs that wait for a read that fails, fail with it`() {
    val asking = CountDownLatch(5)
    whenever(client.instance(1)).doAnswer {
      asking.await()
      Thread.sleep(100)
      throw ZenBpmException.Permanent("no", "GET", "/", 500)
    }

    // Not closed: that would wait for a thread that waits forever.
    val threads = Executors.newVirtualThreadPerTaskExecutor()
    val failures = (1..5).map {
      threads.submit(Callable {
        asking.countDown()
        runCatching { enricher.owningInstance(1) }.exceptionOrNull()
      })
    }.map { it.get(10, TimeUnit.SECONDS) }

    assertThat(failures).hasSize(5).allSatisfy { assertThat(it).isInstanceOf(ZenBpmException.Permanent::class.java) }
    verify(client).instance(1)
  }

  /** A command is repeated for thirty seconds. */
  @Test
  fun `an engine that is away does not hold the thread for as long as a command`() {
    whenever(client.instance(1)).doThrow(unavailable())
    val begun = Instant.now()

    // The two seconds for a node that lags behind are the longest it takes.
    assertThatThrownBy { enricher.owningInstance(1) }.isInstanceOf(ZenBpmException.Unavailable::class.java)

    assertThat(Duration.between(begun, Instant.now())).isLessThan(Duration.ofSeconds(15))
  }

  @Test
  fun `the instance nobody asked for longest is forgotten first`() {
    whenever(client.instance(any())).doAnswer { instanceRef(it.getArgument(0)) }
    listOf<Long>(1, 2, 3, 1, 4).forEach(enricher::owningInstance)

    listOf<Long>(1, 3, 4).forEach(enricher::owningInstance)
    verify(client, times(4)).instance(any())

    enricher.owningInstance(2)
    verify(client, times(2)).instance(2)
  }

  /** For a look, which has other tasks to deliver. */
  @Test
  fun `a caller who does not wait reads what is not remembered once, and it is remembered for all`() {
    val rows = mapOf(1L to instanceRef(1, ProcessType.SUBPROCESS, parent = 2), 2L to instanceRef(2))
    val read = mutableListOf<Long>()

    repeat(2) { assertThat(enricher.owningInstance(1) { read += it; rows.getValue(it) }.key).isEqualTo(2) }

    assertThat(read).containsExactly(1, 2)
    assertThat(enricher.owningInstance(1).key).isEqualTo(2)
    verify(client, never()).instance(any())
    assertThatThrownBy { enricher.owningInstance(3) { error("not there") } }.isInstanceOf(IllegalStateException::class.java)
    whenever(client.instance(3)).doReturn(instanceRef(3))
    assertThat(enricher.owningInstance(3).key).isEqualTo(3)
  }
}
