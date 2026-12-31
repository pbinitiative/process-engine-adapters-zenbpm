/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.decision

import dev.bpmcrafters.processengineapi.CommonRestrictions
import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.decision.DecisionByRefEvaluationCommand
import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationCommand
import dev.bpmcrafters.processengineapi.decision.DecisionEvaluationResult
import dev.bpmcrafters.processengineapi.decision.EvaluateDecisionApi
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Evaluates decisions, see decision 29 in the repository's DECISIONS.md.
 *
 * The latest version of the decision is evaluated, whichever DMN file has it, or with the restriction `processDefinitionVersionTag` the latest one that has this tag. A
 * restriction to a tenant is accepted and has no effect, see decision 27 in the repository's DECISIONS.md.
 *
 * An evaluation changes nothing but the engine's history, so one whose answer is lost is repeated.
 *
 * What the engine cannot evaluate fails the future with [ZenBpmException.Permanent], whose text has the engine's reason. For an expression that cannot be evaluated that
 * reason quotes the whole payload, so take care where such a failure is logged.
 */
class EvaluateDecisionApiImpl(private val commands: EngineCommands) : EvaluateDecisionApi {

  /**
   * @return the result of the decision. What its `asType` does with a single output that has a name, and with a decision that is no table, says the decision above.
   * @throws IllegalArgumentException for a command or a restriction that is not supported, and for a version tag without a text; nothing is evaluated then
   */
  override fun evaluateDecision(command: DecisionEvaluationCommand): CompletableFuture<DecisionEvaluationResult> = when (command) {
    is DecisionByRefEvaluationCommand -> evaluateByRef(command)
    else -> throw IllegalArgumentException("Unsupported evaluation command ${command.javaClass.simpleName}.")
  }

  private fun evaluateByRef(cmd: DecisionByRefEvaluationCommand) =
    commands.execute<_, DecisionEvaluationResult>(cmd, { versionTag(cmd.restrictionSupplier.get()) }) { versionTag ->
      logger.debug { "PROCESS-ENGINE-ZENBPM-153: Evaluating the decision '${cmd.decisionRef}' at ${versionTag?.let { "the version tag '$it'" } ?: "its latest version"}." }
      // once, and not again when the call is repeated
      val payload = cmd.payloadSupplier.get()
      try {
        DecisionEvaluationResultImpl(call { evaluateDecision(cmd.decisionRef, payload, versionTag) })
      } catch (e: ZenBpmException.Permanent) {
        throw if (versionTag == null && isReadAsAPath(cmd.decisionRef, e.status)) e.explained(HOW_A_DOT_IS_READ) else e
      }
    }

  // One with two dots or more is no path the engine can read, and is answered 500.
  private fun isReadAsAPath(decisionRef: String, status: Int?): Boolean = when (decisionRef.count { it == '.' }) {
    0 -> false
    1 -> status == 404
    else -> true
  }

  // The engine takes an empty one for the latest version that has no tag, which nobody asks for in this way.
  private fun versionTag(restrictions: Map<String, String>): String? = ensureSupported(restrictions)[CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG]
    ?.also { require(it.isNotBlank()) { "The restriction ${CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG} has no text. Leave it out for the latest version." } }

  override fun meta(instance: MetaInfoAware): MetaInfo = EmptyMetaInfo

  override fun getSupportedRestrictions(): Set<String> = setOf(
    CommonRestrictions.PROCESS_DEFINITION_VERSION_TAG,
    CommonRestrictions.TENANT_ID,
    CommonRestrictions.WITHOUT_TENANT_ID,
  )

  private companion object {
    const val HOW_A_DOT_IS_READ =
      "At the latest version ZenBPM reads 'a.b' as the decision 'b' of the DMN file whose definitions have the id 'a'. A decision with a dot in its own id is found with a version tag only."
  }
}
