/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.command

import dev.bpmcrafters.processengineapi.MetaInfo

/** What every API of the adapter answers when it is asked for its meta info. The Process Engine API defines nothing it could hold. */
internal data object EmptyMetaInfo : MetaInfo
