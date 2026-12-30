/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

internal class RememberingStartProcessApiTest {

  private val start = CompletableFuture<ProcessInformation>()
  private val started = StartedInstances()
  private val api = RememberingStartProcessApi(object : StartProcessApi {
    override fun startProcess(cmd: StartProcessCommand) = start
    override fun getSupportedRestrictions() = setOf("businessKey")
    override fun meta(instance: MetaInfoAware) = object : MetaInfo {}
  }, started)

  @Test
  fun `the instance is remembered before the caller knows it`() {
    val future = api.startProcess(StartProcessByDefinitionCmd("process", emptyMap()))
    // It runs before the actions added earlier. If the adapter had added its own to this future, it would come too late.
    val knownThen = future.thenApply { started.all }

    start.complete(ProcessInformation("42", emptyMap()))

    assertThat(knownThen.get()).containsExactly(42L)
  }

  @Test
  fun `a start that fails does so with its own exception, for every way to ask`() {
    val failure = IllegalStateException("no")
    val future = api.startProcess(StartProcessByDefinitionCmd("process", emptyMap()))

    start.completeExceptionally(failure)

    assertThat(future.handle { _, e -> e }.get()).isSameAs(failure)
    assertThat(started.all).isEmpty()
  }

  @Test
  fun `an instance whose start nobody waits for any more is remembered as well`() {
    api.startProcess(StartProcessByDefinitionCmd("process", emptyMap())).cancel(true)

    start.complete(ProcessInformation("42", emptyMap()))

    assertThat(started.all).containsExactly(42L)
  }

  @Test
  fun `everything else is that of the adapter`() {
    assertThat(api.getSupportedRestrictions()).containsExactly("businessKey")
  }
}
