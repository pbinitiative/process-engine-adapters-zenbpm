/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.correlation

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.correlation.CorrelateMessageCmd
import dev.bpmcrafters.processengineapi.correlation.CorrelationApi
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Correlates messages with waiting instances. A restriction to a tenant is accepted and has no effect, see decision 27 in the
 * repository's DECISIONS.md.
 *
 * The message goes to the instance that waits for its name and its correlation key. **When there is none, it goes to whatever waits for the name
 * alone.** So a key that belongs to nobody, or an empty one, is no mistake here: it is the only way through this API to an instance that waits
 * without a key.
 *
 * A message whose answer is lost fails with [ZenBpmException.OutcomeUnknown] and is not repeated, see decision 7 in the repository's
 * DECISIONS.md.
 */
class CorrelationApiImpl(private val commands: EngineCommands) : CorrelationApi {

  /** @throws IllegalArgumentException for a restriction that is not supported; nothing is sent then */
  override fun correlateMessage(cmd: CorrelateMessageCmd): CompletableFuture<Empty> = commands.execute(cmd, { ensureSupported(cmd.restrictions) }) {
    // Without the key, which is the application's data.
    logger.debug { "PROCESS-ENGINE-ZENBPM-132: Correlating the message '${cmd.messageName}'." }
    // once, and not again when the call is repeated
    val correlationKey = cmd.correlation.get().correlationKey
    val payload = cmd.payloadSupplier.get()
    call { publishMessage(cmd.messageName, correlationKey, payload) }
    Empty
  }

  override fun meta(instance: MetaInfoAware): MetaInfo = EmptyMetaInfo

  override fun getSupportedRestrictions(): Set<String> = setOf(CommonRestrictions.TENANT_ID, CommonRestrictions.WITHOUT_TENANT_ID)
}
