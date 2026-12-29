/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

/**
 * The result of the decision that was asked for.
 *
 * @property output whatever the decision gives: an object as a `Map`, a list, a bare value, or `null` where no rule matched
 */
data class DecisionResult(val decisionInstanceKey: Long, val output: Any?)
