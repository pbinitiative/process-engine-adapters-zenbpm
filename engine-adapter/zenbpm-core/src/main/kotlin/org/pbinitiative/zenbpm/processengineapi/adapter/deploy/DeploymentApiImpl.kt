/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import dev.bpmcrafters.processengineapi.deploy.DeploymentApi
import dev.bpmcrafters.processengineapi.deploy.DeploymentInformation
import dev.bpmcrafters.processengineapi.deploy.NamedResource
import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EmptyMetaInfo
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.util.concurrent.CompletableFuture
import javax.xml.stream.XMLStreamException

private val logger = KotlinLogging.logger {}

/**
 * Deploys the resources of a bundle one by one, since the engine knows no bundle, see decision 28 in the repository's DECISIONS.md. The
 * whole bundle is checked before the first resource is sent, and what the engine refuses after that leaves the resources before it
 * deployed.
 */
class DeploymentApiImpl(private val commands: EngineCommands) : DeploymentApi {

  /**
   * Reads the streams of the resources before it returns, and does not close them.
   *
   * @return information whose `deploymentKey` holds the keys of the process definitions in the order of the resources, comma separated
   * @throws IllegalArgumentException for a bundle that is empty or has a resource that cannot be deployed; nothing is deployed then
   */
  override fun deploy(cmd: DeployBundleCommand): CompletableFuture<DeploymentInformation> = commands.execute(cmd, { read(cmd.resources) }) { files ->
    logger.debug { "PROCESS-ENGINE-ZENBPM-100: Deploying a bundle of ${files.size} resources." }
    val keys = mutableListOf<Long>()
    files.forEachIndexed { index, file -> keys += deploy(file, before = files.take(index)) }
    DeploymentInformation(deploymentKey = keys.joinToString(","), deploymentTime = null, tenantId = null)
  }

  override fun meta(instance: MetaInfoAware): MetaInfo = EmptyMetaInfo

  private fun EngineCalls.deploy(file: BpmnFile, before: List<BpmnFile>): Long {
    var attempts = 0
    try {
      return call { attempts++; deployProcess(file.content) }.key
    } catch (e: ZenBpmException) {
      // Only a refusal says that nothing happened, and only of its own attempt. One before it may have deployed the resource.
      val refused = attempts == 1 && e is ZenBpmException.Permanent && e.status in 400..499
      val itself = "The resource '${file.name}' " + if (refused) "was not deployed" else "may be deployed all the same"
      throw e.explained("$itself. Deployed before it: ${before.joinToString { "'${it.name}'" }.ifEmpty { "nothing" }}.")
    }
  }

  private class BpmnFile(val name: String, val content: ByteArray)

  private fun read(resources: List<NamedResource>): List<BpmnFile> {
    require(resources.isNotEmpty()) { "Resources must not be empty, at least one resource must be provided." }
    resources.forEach { requireBpmn(it.name) }
    return resources.map { BpmnFile(it.name, content(it)) }.onEach(::requireOneProcess)
  }

  private fun requireBpmn(name: String) {
    require(!name.endsWith(".dmn", ignoreCase = true)) { "The resource '$name' cannot be deployed: decisions are not supported yet." }
    require(name.endsWith(".bpmn", ignoreCase = true)) { "The resource '$name' cannot be deployed: its name does not end with '.bpmn'." }
  }

  private fun content(resource: NamedResource): ByteArray {
    val content = try {
      resource.resourceStream.readAllBytes()
    } catch (e: IOException) {
      throw IllegalArgumentException(
        "The resource '${resource.name}' cannot be read: ${e.message}. Its stream has to be open. The one of NamedResource.fromFile is not in " +
          "version 1.8 of the Process Engine API: open the file yourself and pass its stream to NamedResource.",
        e,
      )
    }
    require(content.isNotEmpty()) { "The resource '${resource.name}' is empty, or its stream was read before." }
    return content
  }

  // The engine would take the elements of all processes for those of the last one, see decision 46 in the repository's DECISIONS.md.
  private fun requireOneProcess(file: BpmnFile) {
    val processes = processes(file)
    require(processes.dropLast(1).all { it.empty }) {
      "The resource '${file.name}' has the processes ${processes.joinToString { "'${it.id}'" }}. ZenBPM deploys one process per file: it would " +
        "run the elements of all of them as '${processes.last().id}' and know none of the others. Put each process into a file of its own."
    }
    require(processes.size < 2 || processes.last().id != null) {
      "The last process of the resource '${file.name}' has no id. ZenBPM would run it under the id of a process in front of it: " +
        "${processes.dropLast(1).joinToString { "'${it.id}'" }}."
    }
  }

  // A file the check cannot read is refused, for the engine takes some of those, and all processes in them.
  private fun processes(file: BpmnFile): List<BpmnProcess> = try {
    bpmnProcesses(file.content)
  } catch (e: XMLStreamException) {
    throw IllegalArgumentException("The resource '${file.name}' is no well-formed XML: ${e.message?.replace(Regex("\\s+"), " ")}", e)
  } catch (e: CharacterCodingException) {
    throw IllegalArgumentException("The resource '${file.name}' is not encoded in UTF-8, the only encoding ZenBPM reads.", e)
  }
}
