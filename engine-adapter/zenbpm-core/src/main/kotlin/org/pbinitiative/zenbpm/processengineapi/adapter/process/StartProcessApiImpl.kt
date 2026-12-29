/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.process

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.process.ProcessInformation
import dev.bpmcrafters.processengineapi.process.StartProcessApi
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Starts process instances. A restriction to a tenant is accepted and has no effect, see decision 27 in the repository's DECISIONS.md.
 *
 * A start whose answer is lost fails with [org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException.OutcomeUnknown] and is
 * not repeated, see decision 7 in the repository's DECISIONS.md.
 */
class StartProcessApiImpl(private val commands: EngineCommands) : StartProcessApi {

  /** @throws IllegalArgumentException for a command or a restriction that is not supported; nothing is started then */
  override fun startProcess(cmd: StartProcessCommand): CompletableFuture<ProcessInformation> = when (cmd) {
    is StartProcessByDefinitionCmd -> startByDefinition(cmd)
    else -> throw IllegalArgumentException("Unsupported start command ${cmd.javaClass.simpleName}.")
  }

  // see decision 22 in the repository's DECISIONS.md
  private fun startByDefinition(cmd: StartProcessByDefinitionCmd) = commands.execute(cmd, { ensureSupported(cmd.restrictions) }) { restrictions ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-101: Starting an instance of the process '${cmd.definitionKey}'." }
    // once, and not again when the call is repeated
    val payload = cmd.payloadSupplier.get()
    call { startInstance(cmd.definitionKey, payload, restrictions[CommonRestrictions.BUSINESS_KEY]) }.toProcessInformation(cmd.definitionKey)
  }

  override fun meta(instance: MetaInfoAware): MetaInfo = EmptyMetaInfo

  override fun getSupportedRestrictions(): Set<String> = setOf(
    CommonRestrictions.PROCESS_DEFINITION_KEY,
    CommonRestrictions.BUSINESS_KEY,
    CommonRestrictions.TENANT_ID,
    CommonRestrictions.WITHOUT_TENANT_ID,
  )

  private fun ProcessInstanceRef.toProcessInformation(bpmnProcessId: String): ProcessInformation {
    if (state == ProcessInstanceState.FAILED) {
      logger.warn { "PROCESS-ENGINE-ZENBPM-102: The instance $key of the process '$bpmnProcessId' was started and has failed. Its incidents say why." }
    }
    return ProcessInformation(
      instanceId = "$key",
      meta = mapOf(
        CommonRestrictions.PROCESS_DEFINITION_ID to "$processDefinitionKey",
        CommonRestrictions.PROCESS_DEFINITION_KEY to bpmnProcessId,
        CommonRestrictions.PROCESS_INSTANCE_ID to "$key",
      ),
    )
  }
}
