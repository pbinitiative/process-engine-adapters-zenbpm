/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import java.time.Duration

/** The longest time a delivery or the window of a correlation takes, so that no sum of a moment and one leaves the range of a date. */
internal val LONGEST_TIME: Duration = Duration.ofDays(365)
