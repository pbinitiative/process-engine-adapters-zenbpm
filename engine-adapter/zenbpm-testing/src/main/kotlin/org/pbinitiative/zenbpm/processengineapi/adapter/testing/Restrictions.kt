/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.CommonRestrictions

/** What a query and an assertion can be restricted by. Any other key is refused, and none is ignored without a word. */
internal val SUPPORTED_RESTRICTIONS: Set<String> = setOf(
  CommonRestrictions.PROCESS_INSTANCE_ID,
  CommonRestrictions.PROCESS_DEFINITION_ID,
  CommonRestrictions.PROCESS_DEFINITION_KEY,
  CommonRestrictions.BUSINESS_KEY,
  CommonRestrictions.ACTIVITY_ID,
  CommonRestrictions.ACTIVITY_INSTANCE_ID,
  CommonRestrictions.EXECUTION_ID,
  CommonRestrictions.TENANT_ID,
  CommonRestrictions.WITHOUT_TENANT_ID,
)

/** These say something of a step and nothing of the instance. */
internal val OF_A_STEP: Set<String> = setOf(CommonRestrictions.ACTIVITY_ID, CommonRestrictions.ACTIVITY_INSTANCE_ID, CommonRestrictions.EXECUTION_ID)

/** Whether one step fits those of the restrictions that say something of a step. */
internal fun Map<String, String>.fitStep(elementId: String, elementInstanceKey: Long?): Boolean =
  filterKeys { it in OF_A_STEP }.all { (key, value) -> value == if (key == CommonRestrictions.ACTIVITY_ID) elementId else "$elementInstanceKey" }

/** The restrictions that exclude something. The engine has no tenants, see decision 27 in the repository's DECISIONS.md. */
internal fun Map<String, String>.withEffect(): Map<String, String> = this - setOf(CommonRestrictions.TENANT_ID, CommonRestrictions.WITHOUT_TENANT_ID)
