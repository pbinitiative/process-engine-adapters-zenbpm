/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmException
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessInstanceRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.ProcessType
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.command.EngineCalls
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/** The instance a job belongs to for the application: the one somebody started or a call activity called. */
internal class OwningInstance(val key: Long, val processDefinitionKey: Long, val bpmnProcessId: String?, val businessKey: String?)

/**
 * Finds out what a job does not say about itself, see decision 11 in the repository's DECISIONS.md, and walks to the instance the caller
 * started, see decision 12 in the repository's DECISIONS.md.
 *
 * The rows of the process instances it read are kept, up to a number of them: only what never changes, so nothing gets old. Jobs of one
 * instance that arrive at the same moment share one read.
 */
class JobEnricher internal constructor(private val calls: EngineCalls, private val maxInstances: Int, private val giveUpAfter: Duration) {

  /** @param maxInstances how many process instances are remembered. The one that was not asked for longest is forgotten first. */
  @JvmOverloads
  constructor(calls: EngineCalls, maxInstances: Int = 10_000) : this(calls, maxInstances, Duration.ofSeconds(5))

  private class Row(val instance: OwningInstance, val parent: Long?)

  // A LinkedHashMap in the order of access changes with every read, so each needs the lock.
  private val rows = object : LinkedHashMap<Long, CompletableFuture<Row>>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<Long, CompletableFuture<Row>>) = size > maxInstances
  }

  /**
   * The instance the row [processInstanceKey] belongs to. The engine keeps a sub-process and the body of a multi-instance element as rows of
   * their own, and a job in them names that row.
   *
   * @throws NoSuchElementException when the engine does not have a row, also not a moment later
   * @throws ZenBpmException when it cannot be asked
   */
  internal tailrec fun owningInstance(processInstanceKey: Long): OwningInstance {
    val row = row(processInstanceKey)
    return if (row.parent == null) row.instance else owningInstance(row.parent)
  }

  /**
   * As the other, for a caller who does not wait: what is not remembered it reads with [read], once. Nobody else shares such a read, because one that fails says less than
   * a read that was repeated.
   */
  internal tailrec fun owningInstance(processInstanceKey: Long, read: (Long) -> ProcessInstanceRef): OwningInstance {
    val row = synchronized(rows) { rows[processInstanceKey] }?.takeIf { it.isDone && !it.isCompletedExceptionally }?.join()
      ?: rowOf(read(processInstanceKey)).also { synchronized(rows) { rows.putIfAbsent(processInstanceKey, CompletableFuture.completedFuture(it)) } }
    return if (row.parent == null) row.instance else owningInstance(row.parent, read)
  }

  /** The key of the element instance a job belongs to, which only the job itself tells. */
  internal fun elementInstanceKey(job: WaitingJobRef): Long = found("job", job.key) { job(job.key) }.elementInstanceKey

  private fun row(key: Long): Row {
    val mine = CompletableFuture<Row>()
    val kept = synchronized(rows) { rows[key] ?: mine.also { rows[key] = it } }
    if (kept === mine) {
      try {
        mine.complete(read(key))
      } catch (e: Throwable) {
        // The next one asks anew.
        synchronized(rows) { rows.remove(key, mine) }
        mine.completeExceptionally(e)
      }
    }
    return try {
      kept.join()
    } catch (e: CompletionException) {
      throw e.cause ?: e
    }
  }

  private fun read(key: Long): Row = rowOf(found("process instance", key) { instance(key) })

  private fun rowOf(row: ProcessInstanceRef): Row {
    // A called process is an instance of its own. What a type is that we do not know, we cannot say, and take the row as it is.
    val partOfParent = row.processType == ProcessType.SUBPROCESS || row.processType == ProcessType.MULTI_INSTANCE
    return Row(OwningInstance(row.key, row.processDefinitionKey, row.bpmnProcessId, row.businessKey), row.parentProcessInstanceKey.takeIf { partOfParent })
  }

  // It holds a thread of the handlers, so it must not wait for as long as a command may.
  private fun <T : Any> found(what: String, key: Long, read: ZenBpmRestClient.() -> T?): T {
    val end = Instant.now() + giveUpAfter
    return calls.readUntil(FRESH, read, { end }) { it != null } ?: throw NoSuchElementException("The engine has no $what $key.")
  }

  private companion object {
    /** How long something may be missing that was written a moment ago: a node that lags behind may answer. */
    val FRESH: Duration = Duration.ofSeconds(2)
  }
}
