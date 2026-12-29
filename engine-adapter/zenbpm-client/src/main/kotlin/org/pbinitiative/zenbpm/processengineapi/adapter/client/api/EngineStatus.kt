/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

/**
 * Which engine answers.
 *
 * @property commit the commit it was built from, which tells more than the version while the engine has no release for each change
 */
data class EngineStatus(val version: String, val commit: String)

/**
 * Whether the engine takes calls.
 *
 * @property reasons what the engine says it waits for, while it is not ready
 */
data class Readiness(val ready: Boolean, val reasons: List<String>)
