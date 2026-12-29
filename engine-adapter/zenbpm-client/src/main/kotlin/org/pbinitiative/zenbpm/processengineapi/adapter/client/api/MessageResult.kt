/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonEnumDefaultValue
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue

/**
 * What a published message did. Both are absent when a message for an event sub-process did not reach its instance, and when an
 * engine older than the pinned one answers, whatever the message did there.
 */
data class MessageResult @JsonCreator constructor(
  @JsonProperty("processInstanceKey") val processInstanceKey: Long? = null,
  @JsonProperty("outcome") val outcome: MessageOutcome? = null,
)

enum class MessageOutcome(@get:JsonValue val wireName: String) {

  /** The message started an instance. */
  STARTED("started"),

  /** An instance that waited took the message. */
  CORRELATED("correlated"),

  /** An outcome this version of the adapter does not know. */
  @JsonEnumDefaultValue
  UNKNOWN("unknown"),
}
