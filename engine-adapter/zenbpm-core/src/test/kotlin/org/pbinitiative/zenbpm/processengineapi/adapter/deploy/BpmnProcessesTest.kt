/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.deploy

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.logged
import java.nio.charset.CharacterCodingException
import javax.xml.stream.XMLStreamException

internal class BpmnProcessesTest {

  @Test
  fun `the processes of a file, in their order`() {
    val pools = TestModel.bpmn("two-pools")

    assertThat(bpmnProcesses(pools.content)).containsExactly(
      BpmnProcess("${pools.id}-customer", empty = false),
      BpmnProcess("${pools.id}-supplier", empty = false),
    )
  }

  @Test
  fun `a process without an element is empty`() {
    assertThat(processes("<a:process id='p'/><a:process id='q'>\n <!-- no element --> </a:process><a:process id='r'><a:task/></a:process>"))
      .containsExactly(BpmnProcess("p", empty = true), BpmnProcess("q", empty = true), BpmnProcess("r", empty = false))
  }

  @Test
  fun `only a child of the root element is a process, and what stands beside it is not in it`() {
    assertThat(processes("<a:x><a:process id='no'/></a:x><a:process id='p'/><a:y><a:z/></a:y>")).containsExactly(BpmnProcess("p", empty = true))
  }

  @Test
  fun `the prefix does not matter, nor whether it is declared`() {
    assertThat(bpmnProcesses("<definitions><process id='p'/><b:process id='q'/><process/></definitions>".encodeToByteArray()).map { it.id })
      .containsExactly("p", "q", null)
  }

  @ParameterizedTest
  @ValueSource(strings = ["no bpmn", "", "<a><process id='p'/>", "<a><process id='p'></a>", "\n<?xml version='1.0'?><a/>", "<a/>b", "<a/><b/>", "<a><process id='p' id='p'/></a>"])
  fun `a file that is not well-formed is an error`(file: String) {
    assertThatThrownBy { bpmnProcesses(file.encodeToByteArray()) }.isInstanceOf(XMLStreamException::class.java)
  }

  /** The parser would print a line of its own to the standard error stream. */
  @Test
  fun `bytes that are no UTF-8 are an error, and nothing is printed`() {
    val file = "<a>".encodeToByteArray() + 0xff.toByte() + "</a>".encodeToByteArray()

    val printed = logged { assertThatThrownBy { bpmnProcesses(file) }.isInstanceOf(CharacterCodingException::class.java) }

    assertThat(printed).isEmpty()
  }

  /** The engine goes by what the file declares, also when every byte would be right. */
  @ParameterizedTest
  @ValueSource(strings = ["ISO-8859-1", "US-ASCII", "UTF8", "UTF-16"])
  fun `a declared encoding other than UTF-8 is an error`(encoding: String) {
    assertThatThrownBy { bpmnProcesses("<?xml version='1.0' encoding='$encoding'?><a/>".encodeToByteArray()) }.isInstanceOf(CharacterCodingException::class.java)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "<?xml version='1.0'?>", "<?xml version='1.0' encoding='utf-8'?>", "<?xml version='1.0' encoding='Utf-8' standalone='yes'?>"])
  fun `one without an encoding, or with UTF-8 in any case, is read`(declaration: String) {
    assertThat(bpmnProcesses("$declaration<a><process id='p'/></a>".encodeToByteArray()).map { it.id }).containsExactly("p")
  }

  @Test
  fun `another version of XML than 1 point 0 is an error`() {
    assertThatThrownBy { bpmnProcesses("<?xml version='1.1'?><a/>".encodeToByteArray()) }.isInstanceOf(XMLStreamException::class.java).hasMessageContaining("1.1")
  }

  @Test
  fun `a byte order mark is passed over`() {
    assertThat(bpmnProcesses("\uFEFF<?xml version='1.0' encoding='UTF-8'?><a><process id='p'/></a>".encodeToByteArray()).map { it.id }).containsExactly("p")
  }

  /** A file may name another one in its document type, or an entity that grows without end. */
  @Test
  fun `a document type is passed over, and an entity it declares is unknown`() {
    val declared = "<!DOCTYPE a [<!ENTITY e '<process id=\"q\"/>'>]><a><process id='p'/></a>"

    assertThat(bpmnProcesses(declared.encodeToByteArray()).map { it.id }).containsExactly("p")
    assertThatThrownBy { bpmnProcesses(declared.replace("</a>", "&e;</a>").encodeToByteArray()) }.isInstanceOf(XMLStreamException::class.java)
  }

  private fun processes(content: String) = bpmnProcesses("<a:definitions xmlns:a='urn:a'>$content</a:definitions>".encodeToByteArray())
}
