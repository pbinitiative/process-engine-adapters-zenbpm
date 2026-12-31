/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

import dev.bpmcrafters.processengineapi.ExecutionMode
import dev.bpmcrafters.processengineapi.deploy.DeployBundleCommand
import dev.bpmcrafters.processengineapi.deploy.DeploymentInformation
import dev.bpmcrafters.processengineapi.deploy.NamedResource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmCommandRetry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.DeployedResource
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCommands
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.resource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.Executor
import javax.xml.stream.XMLStreamException
import kotlin.io.path.writeText

internal class DeploymentApiImplTest {

  private val client = mock<ZenBpmRestClient>()
  private val api = api { it.run() }

  @Test
  fun `the resources are sent in their order, and the information holds their keys`() {
    doReturn(DeployedResource(1, true), DeployedResource(2, false)).whenever(client).deployProcess(any())

    val information = api.deploy(DeployBundleCommand(listOf(named("a.bpmn", "<a/>"), named("b.bpmn", "<b/>")))).join()

    assertThat(information).isEqualTo(DeploymentInformation("1,2", deploymentTime = null, tenantId = null))
    assertThat(sent()).containsExactly("<a/>", "<b/>")
  }

  @Test
  fun `processes and decisions are sent in the order of the bundle, each to its own place`() {
    doReturn(DeployedResource(1, true), DeployedResource(4, true)).whenever(client).deployProcess(any())
    doReturn(DeployedResource(2, true), DeployedResource(3, false)).whenever(client).deployDecisions(any())

    val information = api.deploy(DeployBundleCommand(listOf(named("a.bpmn", "<a/>"), decisions("b.dmn"), decisions("c.dmn", "e"), named("d.bpmn", "<d/>")))).join()

    assertThat(information.deploymentKey).isEqualTo("1,2,3,4")
    inOrder(client) {
      verify(client).deployProcess("<a/>".encodeToByteArray())
      verify(client).deployDecisions("<a><decision id='d'/></a>".encodeToByteArray())
      verify(client).deployDecisions("<a><decision id='e'/></a>".encodeToByteArray())
      verify(client).deployProcess("<d/>".encodeToByteArray())
    }
  }

  @ParameterizedTest
  @ValueSource(strings = ["A.BPMN", "models/v1.0/a.bpmn", "/models/a.Bpmn", "a.dmn.bpmn"])
  fun `case and folder of a name do not matter`(name: String) {
    doReturn(DeployedResource(1, true)).whenever(client).deployProcess(any())

    assertThat(api.deploy(DeployBundleCommand(listOf(named(name)))).join().deploymentKey).isEqualTo("1")
  }

  @ParameterizedTest
  @ValueSource(strings = ["A.DMN", "models/v1.0/a.dmn", "a.bpmn.dmn"])
  fun `nor do they for decisions`(name: String) {
    doReturn(DeployedResource(1, true)).whenever(client).deployDecisions(any())

    assertThat(api.deploy(DeployBundleCommand(listOf(decisions(name)))).join().deploymentKey).isEqualTo("1")
  }

  @Test
  fun `an empty bundle is refused`() {
    assertThatThrownBy { api.deploy(DeployBundleCommand(emptyList())) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("at least one resource")
  }

  @ParameterizedTest
  @ValueSource(strings = ["b.form", "b", "b.bpmn.txt", "b.dmn.txt", "bpmn", "dmn"])
  fun `a bundle with another resource is refused before anything is read or sent`(name: String) {
    val first = named("a.bpmn")

    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(first, named(name)))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'$name'", "'.bpmn'", "'.dmn'")

    assertThat(first.resourceStream.available()).isPositive()
    verifyNoInteractions(client)
  }

  @Test
  fun `a preflight check is refused before anything is read or sent`() {
    val resource = named("a.bpmn")
    val command = spy(DeployBundleCommand(listOf(resource))) { on { executionMode() } doReturn ExecutionMode.PREFLIGHT_CHECK }

    assertThatThrownBy { api.deploy(command) }.isInstanceOf(UnsupportedOperationException::class.java)

    assertThat(resource.resourceStream.available()).isPositive()
    verifyNoInteractions(client)
  }

  @Test
  fun `the caller may close its streams as soon as the call has returned`() {
    doReturn(DeployedResource(1, true)).whenever(client).deployProcess(any())
    val later = mutableListOf<Runnable>()
    var closed = false
    val stream = object : ByteArrayInputStream("<a/>".encodeToByteArray()) {
      override fun readAllBytes(): ByteArray = if (closed) throw IOException("Stream Closed") else super.readAllBytes()

      override fun close() {
        closed = true
      }
    }

    val future = stream.use { api(later::add).deploy(DeployBundleCommand(listOf(NamedResource("a.bpmn", it)))) }
    verifyNoInteractions(client)
    later.single().run()

    assertThat(future.join().deploymentKey).isEqualTo("1")
    assertThat(sent()).containsExactly("<a/>")
  }

  /** The stream may go on behind the resource, as that of an archive does. */
  @Test
  fun `the streams of the caller are not closed`() {
    doReturn(DeployedResource(1, true)).whenever(client).deployProcess(any())
    var closed = false
    val stream = object : ByteArrayInputStream("<a/>".encodeToByteArray()) {
      override fun close() {
        closed = true
      }
    }

    api.deploy(DeployBundleCommand(listOf(NamedResource("a.bpmn", stream)))).join()

    assertThat(closed).isFalse()
  }

  /** `NamedResource.fromFile` closes the stream before it returns the resource. */
  @Test
  fun `a file whose stream is closed already is named, with what to do instead`(@TempDir directory: Path) {
    val file = directory.resolve("a.bpmn").apply { writeText("<a/>") }.toString()

    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(NamedResource.fromFile(file)))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'$file'", "NamedResource.fromFile")
      .hasCauseInstanceOf(IOException::class.java)
  }

  @Test
  fun `a command that is deployed a second time has no content left`() {
    doReturn(DeployedResource(1, true)).whenever(client).deployProcess(any())
    val command = DeployBundleCommand(listOf(named("a.bpmn")))
    api.deploy(command).join()

    assertThatThrownBy { api.deploy(command) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContainingAll("'a.bpmn'", "read before")
  }

  @Test
  fun `a file with more than one process is refused before anything is sent`() {
    val pools = TestModel.bpmn("two-pools")

    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(named("a.bpmn"), pools.resource("both.bpmn")))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'both.bpmn'", "'${pools.id}-customer', '${pools.id}-supplier'")

    verifyNoInteractions(client)
  }

  @Test
  fun `an empty process is accepted in front of the last one, and refused behind it`() {
    doReturn(DeployedResource(1, true)).whenever(client).deployProcess(any())
    val empty = "<process id='partner'/>"
    val full = "<process id='own'><startEvent/></process>"

    assertThat(api.deploy(DeployBundleCommand(listOf(named("a.bpmn", "<d>$empty$full</d>")))).join().deploymentKey).isEqualTo("1")
    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(named("a.bpmn", "<d>$full$empty</d>")))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("'own', 'partner'")
  }

  /** The engine would give it the id of the one in front. */
  @Test
  fun `a last process without an id is refused behind another one, and alone it is left to the engine`() {
    doReturn(DeployedResource(1, true)).whenever(client).deployProcess(any())
    val withoutId = "<process><startEvent/></process>"

    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(named("a.bpmn", "<d><process id='partner'/>$withoutId</d>")))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'a.bpmn'", "no id", "'partner'")
    verifyNoInteractions(client)

    assertThat(api.deploy(DeployBundleCommand(listOf(named("a.bpmn", "<d>$withoutId</d>")))).join().deploymentKey).isEqualTo("1")
  }

  @ParameterizedTest
  @ValueSource(strings = ["<a/>", "<a><process id='p'/></a>", "<a><decision/></a>", "<a><decision id=''/></a>", "<a><b><decision id='d'/></b></a>"])
  fun `a DMN file without a decision that has an id is refused before anything is sent`(content: String) {
    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(named("a.bpmn"), named("b.dmn", content)))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'b.dmn'", "no decision with an id")

    verifyNoInteractions(client)
  }

  @Test
  fun `a decision without an id beside another one is accepted`() {
    doReturn(DeployedResource(1, true)).whenever(client).deployDecisions(any())

    assertThat(api.deploy(DeployBundleCommand(listOf(named("a.dmn", "<a><decision/><decision/><decision id='d'/></a>")))).join().deploymentKey).isEqualTo("1")
  }

  @Test
  fun `a DMN file with two decisions of one id is refused before anything is sent`() {
    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(decisions("a.dmn", "a", "b", "c", "b")))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'a.dmn'", "the id 'b'.")

    verifyNoInteractions(client)
  }

  @Test
  fun `a DMN file whose decisions require each other in a circle is refused before anything is sent`() {
    fun decision(id: String, required: String) = "<decision id='$id'><informationRequirement><requiredDecision href='#$required'/></informationRequirement></decision>"

    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(named("a.dmn", "<a>${decision("a", "b")}${decision("b", "a")}${decision("c", "a")}</a>")))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'a.dmn'", "decisions 'a', 'b' of")

    verifyNoInteractions(client)
  }

  @ParameterizedTest
  @ValueSource(strings = ["no xml", "\n<?xml version='1.0'?><a/>", "<a/>behind the root"])
  fun `a file that is not well-formed is refused before anything is sent, with the reason`(content: String) {
    for (name in listOf("b.bpmn", "b.dmn")) {
      assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(named("a.bpmn"), named(name, content)))) }
        .isInstanceOf(IllegalArgumentException::class.java)
        .hasMessageContainingAll("'$name'", "ParseError")
        .hasMessageNotContaining("\n")
        .hasCauseInstanceOf(XMLStreamException::class.java)
    }

    verifyNoInteractions(client)
  }

  @ParameterizedTest
  @ValueSource(strings = ["a.bpmn", "a.dmn"])
  fun `a file in another encoding is refused before anything is sent`(name: String) {
    val content = "<a>\u00e9</a>".toByteArray(Charsets.ISO_8859_1)

    assertThatThrownBy { api.deploy(DeployBundleCommand(listOf(NamedResource(name, content.inputStream())))) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContainingAll("'$name'", "UTF-8")

    verifyNoInteractions(client)
  }

  @Test
  fun `a failure keeps its class and says what was deployed`() {
    doReturn(DeployedResource(1, true)).doReturn(DeployedResource(2, true)).doThrow(permanent(400)).whenever(client).deployProcess(any())

    val failure = deployFour().exceptionNow() as ZenBpmException.Permanent

    assertThat(failure.status).isEqualTo(400)
    assertThat(failure).hasMessageEndingWith("refused. The resource 'c.bpmn' was not deployed. Deployed before it: 'a.bpmn', 'b.bpmn'.")
    verify(client, times(3)).deployProcess(any())
  }

  @Test
  fun `a DMN file that fails is named with what was deployed, whatever its kind`() {
    doReturn(DeployedResource(1, true)).whenever(client).deployProcess(any())
    doReturn(DeployedResource(2, true)).doThrow(permanent(400)).whenever(client).deployDecisions(any())

    val failure = api.deploy(DeployBundleCommand(listOf(decisions("a.dmn"), named("b.bpmn"), decisions("c.dmn")))).exceptionNow()

    assertThat(failure).hasMessageEndingWith("The resource 'c.dmn' was not deployed. Deployed before it: 'a.dmn', 'b.bpmn'.")
  }

  @Test
  fun `a failure that is no refusal does not claim that nothing happened`() {
    listOf(permanent(500), ZenBpmException.Unavailable("no answer", "POST", "/", null)).forEach { failure ->
      doThrow(failure).whenever(client).deployProcess(any())

      assertThat(deployFour().exceptionNow())
        .hasSameClassAs(failure)
        .hasMessageEndingWith("The resource 'a.bpmn' may be deployed all the same. Deployed before it: nothing.")
    }
  }

  /** The first attempt may have deployed it, and somebody archived it before the second. */
  @Test
  fun `a refusal of a repeated deployment does not claim that nothing happened`() {
    doThrow(ZenBpmException.Unavailable("no answer", "POST", "/", null)).doThrow(permanent(409)).whenever(client).deployProcess(any())
    val patient = DeploymentApiImpl(EngineCommands(client, ZenBpmCommandRetry()) { it.run() })

    val failure = patient.deploy(DeployBundleCommand(listOf(named("a.bpmn")))).exceptionNow() as ZenBpmException.Permanent

    assertThat(failure.status).isEqualTo(409)
    assertThat(failure).hasMessageEndingWith("The resource 'a.bpmn' may be deployed all the same. Deployed before it: nothing.")
    verify(client, times(2)).deployProcess(any())
  }

  @Test
  fun `the meta info is empty and no error`() {
    assertThat(api.meta(api)).isNotNull()
  }

  private fun api(executor: Executor) = DeploymentApiImpl(EngineCommands(client, ZenBpmCommandRetry(Duration.ZERO), executor))

  private fun deployFour() = api.deploy(DeployBundleCommand(listOf("a", "b", "c", "d").map { named("$it.bpmn") }))

  private fun named(name: String, content: String = "<a/>") = NamedResource(name, content.byteInputStream())

  private fun decisions(name: String, vararg ids: String = arrayOf("d")) = named(name, "<a>${ids.joinToString("") { "<decision id='$it'/>" }}</a>")

  private fun permanent(status: Int) = ZenBpmException.Permanent("refused", "POST", "/", status)

  private fun sent(): List<String> {
    val files = argumentCaptor<ByteArray>()
    verify(client, atLeastOnce()).deployProcess(files.capture())
    return files.allValues.map { it.decodeToString() }
  }
}
