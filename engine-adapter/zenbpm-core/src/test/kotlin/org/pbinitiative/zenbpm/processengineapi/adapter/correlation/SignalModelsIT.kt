/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.correlation

import dev.bpmcrafters.processengineapi.process.StartProcessByDefinitionCmd
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.pbinitiative.zenbpm.processengineapi.adapter.EngineUnderTest
import org.pbinitiative.zenbpm.processengineapi.adapter.bundle
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.deploy.DeploymentApiImpl
import org.pbinitiative.zenbpm.processengineapi.adapter.fixtures.TestModel
import org.pbinitiative.zenbpm.processengineapi.adapter.process.StartProcessApiImpl

/** What the engine does with a model that has signals. Most are refused at the deployment, long before [SignalApiImpl] refuses to send one. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class SignalModelsIT {

  private val engine = EngineUnderTest()
  private val deployment = DeploymentApiImpl(engine.commands)

  @AfterAll
  fun close() = engine.close()

  /** Each model deploys with a message in the place of the signal, so the signal is what is refused. */
  @ParameterizedTest
  @MethodSource("events")
  fun `a catch, a throw or a boundary event with a signal is refused at the deployment`(withMessage: TestModel) {
    val withSignal = withMessage
      .with("<bpmn:messageEventDefinition id=\"definition\" messageRef=\"message\"/>", "<bpmn:signalEventDefinition id=\"definition\" signalRef=\"signal\"/>")
      .with("<bpmn:process ", "<bpmn:signal id=\"signal\" name=\"${withMessage.id}\"/><bpmn:process ")

    assertThatThrownBy { deployment.deploy(bundle(withSignal)).get() }
      .cause()
      .isInstanceOfSatisfying(ZenBpmException.Permanent::class.java) { assertThat(it.status).isEqualTo(400) }
    assertThat(engine.client.processDefinitions(withSignal.id).items).isEmpty()

    deployment.deploy(bundle(withMessage)).get()
    assertThat(engine.client.processDefinitions(withMessage.id).items).hasSize(1)
  }

  @Test
  fun `a start and an end event with a signal run as if they had none`() {
    val process = TestModel.bpmn("signal-start-end")
    deployment.deploy(bundle(process)).get()

    val started = StartProcessApiImpl(engine.commands).startProcess(StartProcessByDefinitionCmd(process.id)).get()

    assertThat(engine.client.instance(started.instanceId.toLong())?.state).isEqualTo(ProcessInstanceState.COMPLETED)
  }

  private companion object {
    @JvmStatic
    fun events() = listOf(
      TestModel.bpmn("waits-for-message"),
      TestModel.bpmn("boundary-message"),
      TestModel.bpmn("waits-for-message").with("intermediateCatchEvent", "intermediateThrowEvent").with(
        "<bpmn:incoming>to-wait</bpmn:incoming>",
        "<bpmn:extensionElements><zenbpm:taskDefinition type=\"thrown\"/></bpmn:extensionElements><bpmn:incoming>to-wait</bpmn:incoming>",
      ),
    )
  }
}
