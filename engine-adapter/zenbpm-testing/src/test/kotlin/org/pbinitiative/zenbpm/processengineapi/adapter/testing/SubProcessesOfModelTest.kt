/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class SubProcessesOfModelTest {

  @Test
  fun `an element is told the sub-process right around it, with what that hands out`() {
    val model = SubProcessesOfModel(
      """<?xml version="1.0" encoding="UTF-8"?>
      <b:definitions xmlns:b="http://www.omg.org/spec/BPMN/20100524/MODEL"><b:process id="process"><b:startEvent id="start"/>
        <b:subProcess id="outer"><b:extensionElements><z:ioMapping><z:input source="=1" target="taken"/><z:output source="=1" target="a"/><z:output source="=2" target="b"/></z:ioMapping></b:extensionElements>
          <b:startEvent id="outer-start"/><b:serviceTask id="task"><b:extensionElements><z:ioMapping><z:output source="=1" target="of the task"/></z:ioMapping></b:extensionElements></b:serviceTask>
          <b:subProcess id="inner" triggeredByEvent="true"><b:startEvent id="inner-start"><b:messageEventDefinition id="definition"/></b:startEvent></b:subProcess>
        </b:subProcess></b:process></b:definitions>""",
    )

    assertThat(model.around("start")).isNull()
    assertThat(model.around("outer")).isNull()
    assertThat(model.around("outer-start")!!.run { listOf(id, isEvent, outputs) }).isEqualTo(listOf("outer", false, setOf("a", "b")))
    assertThat(model.around("task")!!.id).isEqualTo("outer")
    assertThat(model.around("inner")!!.id).isEqualTo("outer")
    assertThat(model.around("inner-start")!!.run { listOf(id, isEvent, outputs) }).isEqualTo(listOf("inner", true, emptySet<String>()))
  }
}
