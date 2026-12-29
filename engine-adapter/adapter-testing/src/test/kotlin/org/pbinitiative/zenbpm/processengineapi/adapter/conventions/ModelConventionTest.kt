/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import kotlin.io.path.writeText

internal class ModelConventionTest {

  @TempDir
  lateinit var directory: Path

  @Test
  fun `every model of this repository carries its diagram, and its nodes name their flows`() {
    assertThat(ModelConvention.violations(RepositoryFiles.ofThisBuild())).isEmpty()
  }

  @Test
  fun `a complete model is accepted`() {
    assertThat(violations(MODEL)).isEmpty()
  }

  @ParameterizedTest
  @CsvSource(
    delimiter = '|',
    value = [
      "<b:outgoing>f</b:outgoing>|'s' does not name the flow 'f' as outgoing",
      "<b:incoming>f</b:incoming>|'t' does not name the flow 'f' as incoming",
      "<i:BPMNShape bpmnElement='t'><c:Bounds/></i:BPMNShape>|'t' has no shape",
      "<i:BPMNShape bpmnElement='x'><c:Bounds/></i:BPMNShape>|'x' has no shape",
      "<d:waypoint/>|the flow 'f' has no edge",
      "<b:task id='x'/>|the diagram draws 'x', which the model does not hold",
    ],
    quoteCharacter = '"',
  )
  fun `what is missing in a model is a violation`(removed: String, violation: String) {
    assertThat(MODEL).contains(removed)

    assertThat(violations(MODEL.replaceFirst(removed, ""))).containsExactly("a.bpmn: $violation")
  }

  @Test
  fun `finding no model at all is a failure`() {
    assertThatThrownBy { ModelConvention.violations(RepositoryFiles(directory)) }.hasMessageContaining("no model")
  }

  private fun violations(model: String): List<String> {
    directory.resolve("a.bpmn").writeText(model)
    return ModelConvention.violations(RepositoryFiles(directory))
  }

  private companion object {
    const val MODEL = "<b:definitions xmlns:b='http://www.omg.org/spec/BPMN/20100524/MODEL' xmlns:i='http://www.omg.org/spec/BPMN/20100524/DI'" +
      " xmlns:c='http://www.omg.org/spec/DD/20100524/DC' xmlns:d='http://www.omg.org/spec/DD/20100524/DI'>" +
      "<b:process id='p'>" +
      "<b:startEvent id='s'><b:outgoing>f</b:outgoing></b:startEvent>" +
      "<b:sequenceFlow id='f' sourceRef='s' targetRef='t'/>" +
      "<b:subProcess id='t'><b:incoming>f</b:incoming><b:task id='x'/></b:subProcess>" +
      "</b:process>" +
      "<i:BPMNDiagram><i:BPMNPlane bpmnElement='p'>" +
      "<i:BPMNShape bpmnElement='s'><c:Bounds/></i:BPMNShape>" +
      "<i:BPMNShape bpmnElement='t'><c:Bounds/></i:BPMNShape>" +
      "<i:BPMNShape bpmnElement='x'><c:Bounds/></i:BPMNShape>" +
      "<i:BPMNEdge bpmnElement='f'><d:waypoint/><d:waypoint/></i:BPMNEdge>" +
      "</i:BPMNPlane></i:BPMNDiagram></b:definitions>"
  }
}
