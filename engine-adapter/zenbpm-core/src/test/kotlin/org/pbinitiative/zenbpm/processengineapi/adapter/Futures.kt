/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** What the future is completed with. A test must not hang when nothing completes it. */
internal fun <T> CompletableFuture<T>.within(): T = get(30, TimeUnit.SECONDS)

/** What the future fails with. */
internal fun CompletableFuture<*>.failure(): Throwable = runCatching { within() }.exceptionOrNull().let { checkNotNull((it as ExecutionException).cause) }
