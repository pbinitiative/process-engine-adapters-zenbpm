/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer
import org.springframework.boot.diagnostics.FailureAnalysis
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order

/**
 * A property of the adapter is missing or cannot work.
 *
 * @param name below [ZenBpmAdapterProperties.PREFIX], as an application writes it
 * @property property the full name
 * @property reason what is wrong, as a sentence
 * @property action what to do about it, as a sentence
 */
class ZenBpmPropertyException(name: String, val reason: String, val action: String, cause: Throwable? = null) :
  IllegalArgumentException("The property '${ZenBpmAdapterProperties.PREFIX}.$name' of the ZenBPM adapter cannot be used. $reason $action", cause) {

  val property: String = "${ZenBpmAdapterProperties.PREFIX}.$name"
}

/**
 * Prints a [ZenBpmPropertyException] in place of a stack trace. In front of Spring Boot's own analyzer of bindings, which would take the failure as well: without an order the class path
 * decides.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
internal class ZenBpmPropertyFailureAnalyzer : AbstractFailureAnalyzer<ZenBpmPropertyException>() {

  override fun analyze(rootFailure: Throwable, cause: ZenBpmPropertyException) =
    FailureAnalysis("The ZenBPM adapter cannot start because of the property '${cause.property}'.\n\n${cause.reason}", cause.action, cause)
}

/** The value of a property that has none by default. */
internal inline fun <reified T : Enum<T>> required(name: String, value: T?): T = value ?: throw ZenBpmPropertyException(
  name, "It is required, and it is not set.", "Set it to ${enumValues<T>().joinToString(" or ")}.",
)

/** Runs a check of the client or the core, which knows no properties, and names the property whose value it refuses. */
internal fun <T> checking(name: String, check: () -> T): T = try {
  check()
} catch (e: ZenBpmPropertyException) {
  throw e
} catch (e: RuntimeException) {
  throw ZenBpmPropertyException(name, e.message ?: "It is refused with $e.", "Correct its value.", e)
}
