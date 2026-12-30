/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmNotReadyException
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer
import org.springframework.boot.diagnostics.FailureAnalysis

/** Tells whoever starts an application without its engine what to look at, as the last thing in the log. */
internal class ZenBpmNotReadyFailureAnalyzer : AbstractFailureAnalyzer<ZenBpmNotReadyException>() {

  override fun analyze(rootFailure: Throwable, cause: ZenBpmNotReadyException) = FailureAnalysis(
    cause.message,
    "Start the engine, correct the property '${ZenBpmAdapterProperties.PREFIX}.engine.rest-address', or have the application wait longer with '${ZenBpmAdapterProperties.PREFIX}.engine.startup-wait'.",
    cause,
  )
}
