/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.correlation

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.correlation.SendSignalCmd
import dev.bpmcrafters.processengineapi.correlation.SignalApi
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import java.util.concurrent.CompletableFuture

/**
 * Refuses every signal, because ZenBPM has none, see decision 26 in the repository's DECISIONS.md. It exists for applications that expect the API to
 * be there.
 */
class SignalApiImpl : SignalApi {

  /** Always returns a future that has failed with [UnsupportedOperationException], whatever the restrictions of the command. Its payload is not asked for. */
  override fun sendSignal(cmd: SendSignalCmd): CompletableFuture<Empty> = CompletableFuture.failedFuture(
    UnsupportedOperationException("The signal '${cmd.signalName}' was not sent: ZenBPM has no signals. A message reaches one instance that waits for it, see CorrelationApi.")
  )

  override fun meta(instance: MetaInfoAware): MetaInfo = EmptyMetaInfo

  override fun getSupportedRestrictions(): Set<String> = emptySet()
}
