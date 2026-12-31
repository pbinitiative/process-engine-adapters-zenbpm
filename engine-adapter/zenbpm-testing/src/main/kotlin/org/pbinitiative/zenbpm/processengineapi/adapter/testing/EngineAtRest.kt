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
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * Waits for what the engine still does after it has answered. It runs a sub-process, the body of a multi-instance element and a called process behind its answer, and so what comes after them, see
 * decision 49 in the repository's DECISIONS.md. Until such a piece has run, one of its tokens is stored as running.
 * There is one exception: the end of a sub-process is stored before what follows from it in the instance around, see [Look.stillToFollow].
 *
 * The engine does not always go on where it looks like that. A token of an instance that has failed stays running until the incident is resolved, and some ends of a sub-process are never followed by anything.
 * So when nothing has moved for [STANDSTILL], such a state is taken for one that lasts, and is not waited for again.
 *
 * @param timeout when the wait is given up. That fails nothing, since what was asked for has been done: an instance may be one that never rests.
 */
internal class EngineAtRest(private val reader: InstanceReader, private val timeout: Duration) {

  // Neither changes. A look asks for them again and again.
  private val models = ConcurrentHashMap<Long, SubProcessesOfModel>()
  private val elements = ConcurrentHashMap<Long, String>()

  /** The ends of sub-processes and the running tokens nothing follows from any more, each under its key. */
  private val done = ConcurrentHashMap.newKeySet<Long>()

  /**
   * Returns when the instances, and all they called, wait or have ended. It throws nothing: a command that was carried out does not fail because nobody can see what became of it.
   *
   * @param instances are asked for before each look, for their number may grow. `null` when they cannot be told yet
   */
  fun await(instances: () -> Collection<Long>?) {
    val begun = System.nanoTime()
    var before: Look? = null
    var movedAt = begun
    while (true) {
      val left = timeout - Duration.ofNanos(System.nanoTime() - begun)
      val look = try {
        Look().apply { instances()?.forEach(::at) ?: run { isBusy = true } }
      } catch (e: ZenBpmException.Unavailable) {
        if (left <= Duration.ZERO) return givenUp(e)
        null
      } catch (e: RuntimeException) {
        // To ask again would not change it. Or the test has ended, and the client is closed.
        return if (Thread.currentThread().isInterrupted) Unit else givenUp(e)
      }
      if (look == null || look.rows != before?.rows) movedAt = System.nanoTime()
      if (look != null && !look.isBusy) {
        if (look.expected.isNotEmpty() && System.nanoTime() - movedAt >= STANDSTILL.toNanos()) {
          logger.warn { "PROCESS-ENGINE-ZENBPM-504: The engine has not gone on with the process instances ${look.expected.values.toSortedSet()} for $STANDSTILL, although something was to follow there. A process test does not wait for it any longer." }
          done += look.expected.keys
          look.expected.clear()
        }
        // The rows are read one after the other. Something may have left one and not have been in the next one yet, which a second look would see.
        if (look.expected.isEmpty() && (!look.hasChildren || look.rows == before?.rows)) return done.addAll(look.ended).let { }
      }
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
    await { (top ?: topAround(taskId)?.also { top = it })?.let(::listOf) }
  }

  /** The job tells the row it is in, also when it has ended, and that the one above it. `null` when a node that lags behind does not know one of them yet. */
  private fun topAround(taskId: String): Long? {
    var row = reader.instance((reader.job(taskId.toLong()) ?: return null).processInstanceKey) ?: return null
    while (true) row = reader.instance(row.parentProcessInstanceKey ?: return row.key) ?: return null
  }

  private inner class Look {
    val rows = mutableMapOf<Long, Pair<ProcessInstanceState, Set<Pair<Long, String>>>>()

    /** The engine works on something. */
    var isBusy = false
    var hasChildren = false

    /** The keys of what the engine still has to go on from, as it seems, each with the key of the row where. */
    val expected = mutableMapOf<Long, Long>()

    /** The sub-processes that have ended. */
    val ended = mutableSetOf<Long>()

    fun at(key: Long) {
      // A node that lags behind does not know it yet.
      val row = reader.instance(key) ?: return Unit.also { isBusy = true }
      val tokens = row.activeElementInstances.orEmpty()
      rows[key] = row.state to tokens.mapTo(mutableSetOf()) { it.elementInstanceKey to it.state }
      if (row.state.hasEnded) return
      tokens.filter { it.state == Standing.RUNNING }.forEach { if (row.state == ProcessInstanceState.FAILED) expect(it.elementInstanceKey, row) else isBusy = true }
      val children = reader.childrenOf(row)
      if (children.isNotEmpty()) hasChildren = true
      children.forEach { if (it.state.hasEnded) rows[it.key] = it.state to emptySet() else at(it.key) }
      if (!isBusy) stillToFollow(row, children).forEach { expect(it.key, row) }
    }

    private fun expect(key: Long, row: ProcessInstanceRef) {
      if (key !in done) expected[key] = row.key
    }

    /**
     * The sub-processes that have ended while the row has not gone on yet. The engine stores the one before it begins with the other, and no token runs in between, however long that takes.
     * Then a token waits where the sub-process was. No token waits for an event sub-process. Behind one the row does not have the variables yet that it hands out, or nothing in the row is active and it has not ended.
     */
    private fun stillToFollow(row: ProcessInstanceRef, children: List<ProcessInstanceRef>): List<ProcessInstanceRef> {
      val ends = children.filter { it.processType == ProcessType.SUBPROCESS && it.state == ProcessInstanceState.COMPLETED }
      ended += ends.map { it.key }
      if (ends.all { it.key in done }) return emptyList()
      val model = models.getOrPut(row.processDefinitionKey) { reader.modelOf(row) }
      val (events, embedded) = ends.partition { modelOf(it, model)?.isEvent == true }
      val tokens = row.activeElementInstances.orEmpty()
      // Behind an error nobody catches nothing is active either, and that stays so. It leaves an incident.
      val isOver = tokens.isEmpty() && events.isNotEmpty() && children.all { it.state.hasEnded } && !reader.hasOpenIncident(row)
      if (isOver) return events
      val childOf = if (embedded.isEmpty()) emptyMap() else childrenByToken(reader.subProcessesEnteredBy(row).values, children.filter { it.isPartOfParent }, model)
      return tokens.mapNotNull { childOf[it.elementInstanceKey] }.filter { it.state == ProcessInstanceState.COMPLETED } + events.filter { !row.variables.keys.containsAll(modelOf(it, model)!!.outputs) }
    }

    private fun modelOf(child: ProcessInstanceRef, model: SubProcessesOfModel) = firstElementOf(child)?.let(model::around)

    private fun firstElementOf(child: ProcessInstanceRef): String? = elements[child.key] ?: reader.firstEnteredBy(child)?.elementId?.also { elements[child.key] = it }

    /** A sub-process begins with an element that is in it, and the body of a multi-instance element with that element. */
    private fun elementOf(child: ProcessInstanceRef, model: SubProcessesOfModel) = if (child.processType == ProcessType.SUBPROCESS) modelOf(child, model)?.id else firstElementOf(child)

    /**
     * The engine does not tell which token a child belongs to. The child is of the same element of the model. When there are several of one element, as in a loop or for the items of a multi-instance element,
     * the engine notes the entry in the history, then creates the child, and begins with the next entry only then. So the children follow the entries in their order, and each belongs to one.
     * The times alone do not tell it: they have milliseconds, and the next entry may have that of the child before it. Nor do the keys, which the items all have before the first of them is entered.
     */
    private fun childrenByToken(entries: Collection<HistoryEntry>, children: List<ProcessInstanceRef>, model: SubProcessesOfModel): Map<Long, ProcessInstanceRef> {
      val left = children.sortedBy { it.key }.toMutableList()
      return entries.sortedWith(InstanceReader.IN_ORDER).mapNotNull { entry ->
        // An entry may have none, as that of a multi-instance element without items, which ends at once.
        left.firstOrNull { it.key > entry.key && it.createdAt >= entry.createdAt && (entry.completedAt == null || it.createdAt <= entry.completedAt) && elementOf(it, model) == entry.elementId }
          ?.let { left.remove(it); entry.key to it }
      }.toMap()
    }
  }

  private companion object {
    /** Only spares the engine. That the instance rests does not depend on it. */
    val PAUSE: Duration = Duration.ofMillis(20)

    /** Between the end of a sub-process and what follows from it the engine took up to 1.3 seconds under heavy load, and some milliseconds otherwise. */
    val STANDSTILL: Duration = Duration.ofSeconds(2)
  }
}
