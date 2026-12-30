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
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionAtElementCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import dev.bpmcrafters.processengineapi.process.StartProcessByMessageCmd
import dev.bpmcrafters.processengineapi.process.StartProcessCommand
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageOutcome
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessDefinitionRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.command.inDoubtAt
import org.pbinitiative.zenbpm.processengineapi.adapter.command.publish
import org.pbinitiative.zenbpm.processengineapi.adapter.command.unknownEffect
import java.time.Duration
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Starts process instances. A restriction to a tenant is accepted and has no effect, see decision 27 in the repository's DECISIONS.md.
 *
 * A start by message starts the process that holds the message, whatever the restriction `processDefinitionKey` says: it is accepted at every
 * start and has no effect, see decision 22 in the repository's DECISIONS.md.
 *
 * A start whose answer is lost fails with [ZenBpmException.OutcomeUnknown] and is not repeated, see decision 7 in the repository's
 * DECISIONS.md.
 *
 * @param lookupTime how long a start at an element looks for a process the engine does not know. A node of the engine may not have seen yet
 *   that it was deployed.
 */
class StartProcessApiImpl @JvmOverloads constructor(
  private val commands: EngineCommands,
  private val lookupTime: Duration = Duration.ofSeconds(2),
) : StartProcessApi {

  /** @throws IllegalArgumentException for a command or a restriction that is not supported; nothing is started then */
  override fun startProcess(cmd: StartProcessCommand): CompletableFuture<ProcessInformation> = when (cmd) {
    is StartProcessByDefinitionCmd -> startByDefinition(cmd)
    is StartProcessByDefinitionAtElementCmd -> startAtElement(cmd)
    is StartProcessByMessageCmd -> startByMessage(cmd)
    else -> throw IllegalArgumentException("Unsupported start command ${cmd.javaClass.simpleName}.")
  }

  // see decision 22 in the repository's DECISIONS.md
  private fun startByDefinition(cmd: StartProcessByDefinitionCmd) = commands.execute(cmd, { businessKey(cmd.restrictions) }) { businessKey ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-101: Starting an instance of the process '${cmd.definitionKey}'." }
    // once, and not again when the call is repeated
    val payload = cmd.payloadSupplier.get()
    // Not 404: a first step that fails like that is answered with the instance.
    inDoubtAt(409, 500) { call { startInstance(cmd.definitionKey, payload, businessKey) } }
      .toProcessInformation(cmd.definitionKey)
  }

  // see decision 23 in the repository's DECISIONS.md
  private fun startAtElement(cmd: StartProcessByDefinitionAtElementCmd) = commands.execute(cmd, { ensureNoBusinessKey(cmd.restrictions) }) {
    logger.debug { "PROCESS-ENGINE-ZENBPM-103: Starting an instance of the process '${cmd.definitionKey}' at the element '${cmd.elementId}'." }
    val payload = cmd.payloadSupplier.get()
    val definition = latestDefinition(cmd.definitionKey)
    inDoubtAt(404, 409, 500) { call { startInstanceAt(definition.key, listOf(cmd.elementId), payload) } }.toProcessInformation(cmd.definitionKey)
  }

  // see decision 38 in the repository's DECISIONS.md
  private fun startByMessage(cmd: StartProcessByMessageCmd) = commands.execute(cmd, { ensureNoBusinessKey(cmd.restrictions) }) {
    logger.debug { "PROCESS-ENGINE-ZENBPM-134: Starting an instance with the message '${cmd.messageName}'." }
    val result = publish(cmd.messageName, correlationKey = null, cmd.payloadSupplier.get())
    val instance = result.processInstanceKey
    when {
      instance == null -> throw unknownEffect(cmd.messageName)
      // The answer names no definition.
      result.outcome == MessageOutcome.STARTED -> ProcessInformation("$instance", mapOf(CommonRestrictions.PROCESS_INSTANCE_ID to "$instance"))
      result.outcome == MessageOutcome.CORRELATED -> throw takenByAnother(cmd.messageName, instance)
      else -> throw unknownEffect(cmd.messageName)
    }
  }

  // Permanent, though the engine did something: what it did is known, and a repetition would not help.
  private fun takenByAnother(messageName: String, instance: Long) = ZenBpmException.Permanent(
    "The message '$messageName' started no instance. The instance $instance, which may be the row of a sub-process, waited for it without a correlation key, or " +
      "with an empty one, and used it up. That does not say that it has the payload or went on",
    "POST", "/v1/messages", 201,
  )

  private fun EngineCalls.latestDefinition(bpmnProcessId: String): ProcessDefinitionRef =
    readUntil(lookupTime, { processDefinitions(bpmnProcessId, onlyLatest = true).items }) { it.isNotEmpty() }
      // A cluster whose nodes once disagreed can hold a version twice. The engine takes the higher key then.
      .maxWithOrNull(compareBy({ it.version }, { it.key }))
      // The class a start of an unknown process has. The status is that of the list, since nobody answered 404.
      ?: throw ZenBpmException.Permanent("The engine knows no process '$bpmnProcessId'", "GET", "/v1/process-definitions", 200)

  private fun businessKey(restrictions: Map<String, String>): String? = ensureSupported(restrictions)[CommonRestrictions.BUSINESS_KEY]

  // The engine takes one only at a start by definition. It would be lost without an error.
  private fun ensureNoBusinessKey(restrictions: Map<String, String>) {
    ensureSupported(restrictions)
    require(CommonRestrictions.BUSINESS_KEY !in restrictions) { "ZenBPM takes a business key only at a start by definition, not at an element or by message." }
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
