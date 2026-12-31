/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobFilter
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobState
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls

/**
 * The active jobs of one type, by key. A page is read when the sequence gets to it.
 *
 * The engine answers a page with `500` when its jobs have too many variables together, and says so in its text only. So a page that is refused is read again in smaller ones, down to
 * single jobs. That happens anew each time: how large a page may be depends on the jobs in it. See decision 17 in the repository's DECISIONS.md.
 *
 * @param passedOver is told the position of a job that is refused even alone. When all of a smallest group are, size may not be the reason. Then a page behind the last job is asked for, which has nothing in
 * it that could be too large, and if that is refused as well, the failure is thrown.
 */
internal class ActiveJobs(private val calls: EngineCalls, private val type: String, private val passedOver: (Int) -> Unit) {

  // The engine refuses because of the size, and not whatever it is asked.
  private var isSize = false

  fun all(): Sequence<JobRef> = sequence {
    var page = 1
    while (!read(page++, 0)) Unit
  }

  /** @return whether nothing comes after this page */
  private suspend fun SequenceScope<JobRef>.read(page: Int, step: Int): Boolean {
    val size = SIZES[step]
    val answer = try {
      calls.once { jobs(JobFilter(type, state = JobState.ACTIVE), page, size) }
    } catch (e: ZenBpmException.Permanent) {
      if (e.status != 500) throw e
      return if (step + 2 < SIZES.size) readInParts(page, step) else readAlone(page, size, e)
    }
    yieldAll(answer.items)
    return answer.last
  }

  private suspend fun SequenceScope<JobRef>.readInParts(page: Int, step: Int): Boolean {
    val parts = SIZES[step] / SIZES[step + 1]
    return (1..parts).any { read((page - 1) * parts + it, step + 1) }
  }

  /** Reads the jobs of a smallest group one by one. */
  private suspend fun SequenceScope<JobRef>.readAlone(page: Int, size: Int, refusal: ZenBpmException): Boolean {
    val refused = mutableListOf<Int>()
    var last = false
    for (position in (page - 1) * size + 1..page * size) {
      val answer = try {
        calls.once { jobs(JobFilter(type, state = JobState.ACTIVE), position, 1) }
      } catch (e: ZenBpmException.Permanent) {
        if (e.status != 500) throw e
        refused += position
        continue
      }
      yieldAll(answer.items)
      last = answer.last
      if (last) break
    }
    if (refused.size == size && !isSize) {
      if (refusesEvenNothing()) throw refusal
      isSize = true
    }
    refused.forEach(passedOver)
    return last
  }

  private fun refusesEvenNothing(): Boolean = try {
    calls.once { jobs(JobFilter(type, state = JobState.ACTIVE), BEHIND_ALL, 1) }
    false
  } catch (e: ZenBpmException.Permanent) {
    if (e.status != 500) throw e
    true
  }

  private companion object {
    /** A position no job has. The engine computes with 32 bits here. */
    const val BEHIND_ALL = 1_000_000_000

    /** The sizes of a page, each a part of the one before it. */
    val SIZES = listOf(ZenBpmRestClient.MAX_PAGE_SIZE, 50, 25, 5, 1)
  }
}
