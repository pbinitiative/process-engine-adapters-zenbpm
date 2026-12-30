/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import dev.bpmcrafters.processengineapi.testing.api.ProcessTestContext
import dev.bpmcrafters.processengineapi.testing.bootstrap.ProcessTestInitializationRequest
import dev.bpmcrafters.processengineapi.testing.bootstrap.ProcessTestInitializer

/**
 * Runs the process tests of `process-engine-api-testing` on ZenBPM: `@UseProcessTestInitializer(qualifier = "zenbpm")`.
 *
 * Without a setting the engine runs in a container, started by the first test and shared by all tests of the JVM. Every test gets a context of its own, which cancels the process
 * instances it started when it is closed, see decision 33 in the repository's DECISIONS.md.
 *
 * The settings are given as `configuration` of the annotation, or by a property provider named there. A system property is none.
 *
 * | Setting | Meaning | Default |
 * |---|---|---|
 * | `zenbpm.image` | the image of the engine | the one this version of the adapter is tested against |
 * | `zenbpm.rest-address`, `zenbpm.grpc-address` | an engine that already runs, as `http://host:port` and `host:port`. Both or neither, and not together with an image | a container |
 * | `zenbpm.test-mode` | whether that engine runs with `CLUSTER_ENGINE_TEST_MODE=true`, so that a test may move its timers. For a container it always does | `false` |
 * | `zenbpm.timeout` | how long an assertion waits, as in `PT15S`. Also how long the start of a test waits for an engine that already runs or whose image is named, how long a command is repeated while the engine cannot be reached, and how long an operation waits for what it set off | 15 seconds |
 * | `zenbpm.poll-interval` | the time between two attempts of an assertion | 100 milliseconds |
 * | `zenbpm.user-task-job-types` | the job types whose user tasks a handler of the test gets, separated by commas. Queries and assertions find user tasks of every type | `user-task-type` |
 */
class ZenBpmProcessTestInitializer : ProcessTestInitializer {

  override fun qualifier(): String = QUALIFIER

  /** @throws IllegalArgumentException for a setting that is unknown or cannot be used */
  override fun initialize(request: ProcessTestInitializationRequest): ProcessTestContext =
    ZenBpmProcessTestContext.open(ZenBpmProcessTestSettings.from(request.configuration))

  companion object {
    const val QUALIFIER = "zenbpm"
  }
}
