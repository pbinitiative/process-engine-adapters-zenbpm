/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

/** Answers of the pinned engine, as [RecordedAnswersIT] wrote them down. */
internal object RecordedAnswers {

  const val DIRECTORY = "src/test/resources/org/pbinitiative/zenbpm/processengineapi/adapter/client/recorded"

  fun read(name: String): String =
    checkNotNull(RecordedAnswers::class.java.getResource("recorded/$name.json")) { "There is no recorded answer '$name'." }.readText()
}
