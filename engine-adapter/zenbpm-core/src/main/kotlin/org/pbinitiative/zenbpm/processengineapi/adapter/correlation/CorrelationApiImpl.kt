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
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageOutcome
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.command.LONGEST_TIME
import org.pbinitiative.zenbpm.processengineapi.adapter.command.publish
import java.time.Duration
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Correlates messages with waiting instances. A restriction to a tenant is accepted and has no effect, see decision 27 in the
 * repository's DECISIONS.md.
 *
 * The message goes to the instance that waits for its name and its correlation key. **When there is none, it goes to whatever waits for the name
 * alone,** and an instance whose key is an empty string is one of those. So a key that belongs to nobody, or an empty one, is no mistake here: it
 * is the only way through this API to an instance that waits without a key. When what waits is a process that begins with this message, an instance of it is started, and a warning names it.
 *
 * That the future completes says that something took the message, and not that it was the instance with this key, nor that this instance has the
 * payload and went on: the engine does not tell these apart, see decision 25 in the repository's DECISIONS.md. When nothing waits, the future fails with [ZenBpmException.NotWaiting]. The engine
 * keeps no message for later.
 *
 * A message whose answer is lost fails with [ZenBpmException.OutcomeUnknown] and is not repeated, see decision 7 in the repository's
 * DECISIONS.md.
 *
 * @param retryWindow how long a message nothing waits for is published again, for an application that may be faster than its process. **It can do harm:**
 *   the engine gives the same answer when an instance took the message and a step after that failed, and then every repetition is one message more.
 *   It can start an instance, or leave one more failed instance behind. The window ends early when the future is done, as after `cancel` or
 *   `orTimeout`; a message that is under way then is not taken back. Waiting with `get` and a time limit does not end it.
 */
class CorrelationApiImpl @JvmOverloads constructor(
  private val commands: EngineCommands,
  private val retryWindow: Duration = Duration.ZERO,
) : CorrelationApi {

  init {
    require(!retryWindow.isNegative) { "A message cannot be published again for $retryWindow." }
    require(retryWindow <= LONGEST_TIME) { "The time a message is published again is $retryWindow, and cannot be longer than ${LONGEST_TIME.toDays()} days." }
  }

  /** @throws IllegalArgumentException for a restriction that is not supported; nothing is sent then */
  override fun correlateMessage(cmd: CorrelateMessageCmd): CompletableFuture<Empty> = commands.execute(cmd, { ensureSupported(cmd.restrictions) }) {
    // Without the key, which is the application's data.
    logger.debug { "PROCESS-ENGINE-ZENBPM-132: Correlating the message '${cmd.messageName}'." }
    // once, and not again when the call is repeated
    val correlationKey = cmd.correlation.get().correlationKey
    val payload = cmd.payloadSupplier.get()
    val result = publish(cmd.messageName, correlationKey, payload, retryWindow)
    // Not a failure: the instance runs, and a caller who repeats the command would start another one.
    if (result.outcome == MessageOutcome.STARTED) logger.warn {
      "PROCESS-ENGINE-ZENBPM-133: No instance waited for the message '${cmd.messageName}' with its correlation key, so it started the new instance ${result.processInstanceKey}."
    }
    Empty
  }

  override fun meta(instance: MetaInfoAware): MetaInfo = EmptyMetaInfo

  override fun getSupportedRestrictions(): Set<String> = setOf(CommonRestrictions.TENANT_ID, CommonRestrictions.WITHOUT_TENANT_ID)
}
