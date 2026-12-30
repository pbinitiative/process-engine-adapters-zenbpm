/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.testing

import io.github.oshai.kotlinlogging.KotlinLogging
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.HistoryEntry
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import java.time.Duration

private val logger = KotlinLogging.logger {}

/**
 * Waits for what the engine still does after it has answered. It runs a sub-process, the body of a multi-instance element and a called process behind its answer, and so what comes after them, see
 * decision 49 in the repository's DECISIONS.md. Until such a piece has run, one of its tokens is stored as running.
 * There is one exception: the end of a sub-process is stored before what follows from it in the instance around, see [Look.isBehind].
 *
 * @param timeout when the wait is given up. That fails nothing, since what was asked for has been done: an instance may be one that never rests.
 */
internal class EngineAtRest(private val reader: InstanceReader, private val timeout: Duration) {

  /**
   * Returns when the instances, and all they called, wait or have ended. It throws nothing: a command that was carried out does not fail because nobody can see what became of it.
   *
   * @param instances are asked for before each look, for their number may grow
   */
  fun await(instances: () -> Collection<Long>) {
    val begun = System.nanoTime()
    var before: Look? = null
    while (true) {
      val left = timeout - Duration.ofNanos(System.nanoTime() - begun)
      val look = try {
        Look().apply { instances().forEach(::at) }
      } catch (e: ZenBpmException.Unavailable) {
        if (left <= Duration.ZERO) return givenUp(e)
        null
      } catch (e: RuntimeException) {
        // To ask again would not change it. Or the test has ended, and the client is closed.
        return if (Thread.currentThread().isInterrupted) Unit else givenUp(e)
      }
      // The rows are read one after the other. Something may have left one and not have been in the next one yet, which a second look would see.
      if (look != null && !look.isBusy && (!look.hasChildren || look.rows == before?.rows)) return
      if (left <= Duration.ZERO) return givenUp(null)
      before = look
      try {
        Thread.sleep(minOf(PAUSE, left))
      } catch (_: InterruptedException) {
        return Thread.currentThread().interrupt()
      }
    }
  }

  private fun givenUp(e: RuntimeException?) = logger.warn(e) {
    "PROCESS-ENGINE-ZENBPM-503: It cannot be said that the engine has done all that follows from the last operation of a process test${if (e == null) ", and $timeout are over" else ""}. The test goes on, and may see " +
      "its process instances on their way."
  }

  /** As [await], for the instance a task belongs to and those around it. */
  fun awaitAround(taskId: String) {
    var top: Long? = null
    await { listOfNotNull(top ?: topAround(taskId)?.also { top = it }) }
  }

  /** The job tells the row it is in, also when it has ended, and that the one above it. */
  private fun topAround(taskId: String): Long? =
    reader.job(taskId.toLong())?.let { job -> generateSequence(reader.instance(job.processInstanceKey)) { it.parentProcessInstanceKey?.let(reader::instance) }.lastOrNull()?.key }

  private inner class Look {
    val rows = mutableMapOf<Long, Pair<ProcessInstanceState, Set<Pair<Long, String>>>>()
    var isBusy = false
    var hasChildren = false

    fun at(key: Long) {
      // A node that lags behind does not know it yet.
      val row = reader.instance(key) ?: return Unit.also { isBusy = true }
      val tokens = row.activeElementInstances.orEmpty().mapTo(mutableSetOf()) { it.elementInstanceKey to it.state }
      rows[key] = row.state to tokens
      if (row.state.hasEnded) return
      if (tokens.any { (_, state) -> state == Standing.RUNNING }) isBusy = true
      val children = reader.childrenOf(row)
      if (children.isNotEmpty()) hasChildren = true
      children.forEach { if (it.state.hasEnded) rows[it.key] = it.state to emptySet() else at(it.key) }
      if (!isBusy && isBehind(row, children)) isBusy = true
    }

    /**
     * Whether a sub-process in the row has ended, and the row has not gone on yet. The engine stores the one before it begins with the other, and no token runs in between, however long that takes.
     * Then a token waits where the sub-process was, or, behind an event sub-process, nothing in the row is active and it has not ended.
     */
    private fun isBehind(row: ProcessInstanceRef, children: List<ProcessInstanceRef>): Boolean {
      if (children.none { it.processType == ProcessType.SUBPROCESS && it.state == ProcessInstanceState.COMPLETED }) return false
      val tokens = row.activeElementInstances.orEmpty()
      if (tokens.isEmpty()) return children.all { it.state.hasEnded }
      val entered = reader.subProcessesEnteredBy(row)
      return tokens.any { token -> entered[token.elementInstanceKey]?.let { childOf(it, children) }?.state == ProcessInstanceState.COMPLETED }
    }

    /** The engine does not tell which token a child belongs to. It creates the child right after the entry in the history, and nothing else in the row between the two. */
    private fun childOf(entry: HistoryEntry, children: List<ProcessInstanceRef>): ProcessInstanceRef? =
      children.filter { it.key > entry.key && it.createdAt >= entry.createdAt }.minByOrNull { it.key }
  }

  private companion object {
    /** Only spares the engine. That the instance rests does not depend on it. */
    val PAUSE: Duration = Duration.ofMillis(20)
  }
}
