/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.MessageResult
import java.time.Duration

/**
 * Publishes a message, once more while nothing waits for it and the [window] is open. Any message can do two things, whoever sends it: start an
 * instance, or reach one that waits. So a failure is in doubt about both, see decision 25 in the repository's DECISIONS.md.
 *
 * @return an answer that names an outcome. One that does not is a failure, and like every other it says when there were messages before it.
 */
internal fun EngineCalls.publish(name: String, correlationKey: String?, payload: Map<String, Any?>, window: Duration = Duration.ZERO): MessageResult {
  val doubt = "The message '$name' may have had an effect all the same: the engine answers like this also when it started an instance, or reached one " +
    "that waited, and a step after that failed. Look for that instance before you repeat this."
  return inDoubtAt(404, 500, doubt = doubt) {
    callUntilSomethingWaits(window) {
      publishMessage(name, correlationKey, payload).also { if (it.outcome == null) throw unknownEffect(name) }
    }
  }
}

/** The engine took the message [name] and does not say what became of it. */
internal fun unknownEffect(name: String) = ZenBpmException.OutcomeUnknown(
  "The engine took the message '$name' and does not say what it did. Either the message was meant for an event sub-process and did not reach its instance, or " +
    "the engine is not the one this adapter is made for: an older one never says it. Look for the effect before you repeat this.",
  "POST", "/v1/messages", 201,
)
