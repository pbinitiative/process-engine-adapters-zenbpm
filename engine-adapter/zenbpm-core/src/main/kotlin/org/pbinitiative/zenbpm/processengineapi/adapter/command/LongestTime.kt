/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import java.time.Duration

/** No time the adapter is configured with is longer, so that no sum of a moment and one leaves the range of a date. */
internal val LONGEST_TIME: Duration = Duration.ofDays(365)
