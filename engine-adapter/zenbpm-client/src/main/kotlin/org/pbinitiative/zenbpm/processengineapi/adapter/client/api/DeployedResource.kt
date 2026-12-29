/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

/**
 * A deployed file.
 *
 * @property key the process definition, or the definition of the DMN file
 * @property created `false` when the engine already had this content as the latest version, and [key] is that one's
 */
data class DeployedResource(val key: Long, val created: Boolean)
