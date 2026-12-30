/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.pbinitiative.zenbpm.processengineapi.adapter.task.RefreshableDelivery
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** When it looks. What a look does is tested in the core. */
@ExtendWith(OutputCaptureExtension::class)
class ScheduledUserTaskDeliveryTest {

  private val looks = CopyOnWriteArrayList<Instant>()
  private val release = CountDownLatch(1)

  @Volatile
  private var closed = 0

  private open inner class Delivery(private val look: (Int) -> Unit = {}) : RefreshableDelivery, AutoCloseable {
    override fun refresh() {
      looks += Instant.now()
      look(looks.size)
    }

    override fun close() {
      closed++
    }
  }

  @AfterEach
  fun release() = release.countDown()

  private fun scheduled(every: Duration, look: (Int) -> Unit = {}) = ScheduledUserTaskDelivery(Delivery(look), every)

  private fun ScheduledUserTaskDelivery.stop() {
    beginStop()
    awaitEnd(Duration.ofSeconds(10))
  }

  @Test
  fun `the first look comes at once`() {
    val scheduled = scheduled(Duration.ofHours(1))

    scheduled.start()

    eventually { looks.size == 1 }
    scheduled.stop()
  }

  @Test
  fun `a look that fails does not end the looks, whatever it throws`(output: CapturedOutput) {
    val scheduled = scheduled(Duration.ofMillis(50)) { if (it == 1) throw NoClassDefFoundError("gone") else if (it == 2) error("no") }

    scheduled.start()

    eventually { looks.size >= 4 }
    scheduled.stop()
    assertThat(output.all.split("PROCESS-ENGINE-ZENBPM-402")).hasSize(3)
  }

  @Test
  fun `a look that takes long is not followed by those it held up`() {
    val scheduled = scheduled(Duration.ofMillis(400)) { if (it == 1) Thread.sleep(2000) }

    scheduled.start()

    eventually { looks.size >= 3 }
    scheduled.stop()
    assertThat(Duration.between(looks[1], looks[2])).isGreaterThan(Duration.ofMillis(300))
  }

  @Test
  fun `after the stop there is no look and no thread, and the one that runs is waited for`(output: CapturedOutput) {
    val running = CountDownLatch(1)
    val scheduled = scheduled(Duration.ofMillis(10)) {
      running.countDown()
      release.await()
    }
    scheduled.start()
    running.await()

    scheduled.beginStop()
    assertThat(closed).isEqualTo(1)
    scheduled.awaitEnd(Duration.ofMillis(200))
    assertThat(output.all).contains("PROCESS-ENGINE-ZENBPM-403")
    release.countDown()
    scheduled.awaitEnd(Duration.ofSeconds(10))

    assertThat(looks).hasSize(1)
    assertThat(Thread.getAllStackTraces().keys.map { it.name }).doesNotContain("zenbpm-user-tasks")
  }
}
