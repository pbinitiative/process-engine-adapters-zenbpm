/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.task

import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.impl.task.TaskSubscriptionHandle
import dev.bpmcrafters.processengineapi.task.TaskInformation
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobRef
import java.time.Instant
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What this application instance knows of a user task, see decision 17 in the repository's DECISIONS.md. The look, which also runs the handlers, and the commands of
 * the application act on it at the same time. Each method is one atomic step.
 */
internal class OpenUserTask(val key: Long, private val repository: SubscriptionRepository, look: Long) {

  /** @param final whether the job can never be active again. One that failed can, when its incident is resolved. */
  private class End(val final: Boolean, val at: Instant)

  /** An end that a command found and did not bring about. */
  private class Seen(val reason: String, val final: Boolean)

  private val state = ReentrantLock()

  // The last delivery the application has seen. Its handler may have thrown, and may have stored the task before that.
  private var delivered: DeliveredTask? = null

  // The subscription that was chosen last. Its handler was not called yet when something kept the payload from being read.
  private var chosen: TaskSubscriptionHandle? = null

  // The reason of a delivery that was begun and did not come to its end.
  private var owed: String? = null

  // The application changed the payload, and no delivery was begun since.
  private var changed = false

  // When the payload is read once more after a change: the node that answered before may not have seen it.
  private var checkAt: Instant? = null

  // The payload the handler was given last, see [digestOf]. The payload itself may be large.
  private var shown: List<Byte>? = null

  // The variables the application deleted. The job has a copy of them, also when it has ended.
  private val deleted = mutableSetOf<String>()

  // Failures in a row, and the look the task is offered at again.
  private var failures = 0
  private var offeredAt = 0L

  private var end: End? = null

  // The last look that had begun when the task became known here or ended. What it lists may be older than that.
  private var since = look

  // How many complete looks in a row did not list a task of which nothing but its key is to be remembered.
  private var misses = 0

  // The engine had no such job when it was asked last.
  private var absent = false

  // Its handler runs.
  private var handling = false

  // The end of the task while that was so.
  private var untold: Termination? = null

  // Commands of the application whose answer has not come.
  private var commands = 0

  // What one of them found, while another may be the one that ended the task.
  private var seen: Seen? = null

  private var forgotten = false

  // No handler is called any more.
  private val isOver get() = forgotten || end != null || seen != null

  val taskId: String get() = "$key"

  /** Who the task belongs to while that subscription lasts. */
  val subscription: TaskSubscriptionHandle? get() = state.withLock { chosen }

  /** The last look at which the job could not be read by its key. */
  var unreadAt = 0L
    get() = state.withLock { field }
    set(value) = state.withLock { field = value }

  /** Whether the application has the task and has not heard of its end. */
  val isOpen: Boolean get() = state.withLock { delivered != null && end == null }

  /** Whether a handler of this application instance got the task, open or not. */
  val wasDelivered: Boolean get() = state.withLock { delivered != null }

  /**
   * This [look] lists the task as an active one. What that says of a task that ended here depends on how it ended: the list may be older than the end, or come from a
   * node that lags behind, or the job may really be active again.
   */
  fun listed(look: Long, now: Instant): Listed = state.withLock {
    absent = false
    val end = end
    if (end != null && look <= since) return Listed.IGNORED
    misses = 0
    when {
      end == null -> Listed.OPEN
      end.final || commands > 0 || look < offeredAt || now < end.at + SETTLED -> Listed.IGNORED
      else -> Listed.DOUBTFUL
    }
  }

  /** The job of a task that ended here is active, as this [look] read. `false` when the task has ended once more since the look began. */
  fun revive(look: Long): Boolean = state.withLock {
    if (end == null || look <= since || forgotten) return false
    end = null
    delivered = null
    chosen = null
    failures = 0
    offeredAt = 0
    // They belong to the job as it was. Now that it is active again, the engine has mapped its inputs anew. A late answer to an earlier command cannot follow: no task is revived before that.
    deleted.clear()
    changed = false
    checkAt = null
    true
  }

  /** The engine says that the task, which ended here, will never be active again. */
  fun endedForGood(): Unit = state.withLock { end = end?.let { End(true, it.at) } }

  /**
   * The engine was asked for the job, and has it or not. Whether it had none the last time either: the first time a node may have answered that lags behind.
   */
  fun isGone(job: JobRef?): Boolean = state.withLock { (absent && job == null).also { absent = job == null } }

  /** This complete [look] does not list the task, which is not open. Whether nothing has to be remembered of it any more. */
  fun missed(look: Long): Boolean = state.withLock {
    if (isOpen || commands > 0 || look <= since) return false
    ++misses >= FORGOTTEN_AFTER
  }

  /** Whether a command of the application is under way. */
  val isCommanded: Boolean get() = state.withLock { commands > 0 }

  /**
   * The application sent a command for the task. Until [commandEnds] no look ends the task, forgets it or takes it for a new one: the command knows better how it ended, and may
   * still be telling the application.
   */
  fun commandBegins(): Unit = state.withLock { commands++ }

  /**
   * A command found that the task has ended, and did not end it. Another one may have, whose answer is still on its way, and that one knows how. So the end waits for the last command
   * that is under way.
   */
  fun endSeen(reason: String, final: Boolean): Unit = state.withLock {
    if (forgotten) return
    if (seen == null || final) seen = Seen(reason, final)
  }

  /**
   * A command is over. The last one ends the task if one of them found that it has ended, and none that it did it itself.
   *
   * @return what the application has to be told. The command is over only after that, with [commandEnded]. With `null` it is over now.
   */
  fun commandEnds(look: Long, now: Instant): Termination? = state.withLock {
    val termination = seen?.takeIf { commands == 1 }?.let { end(it.reason, it.final, look, now) }
    if (termination == null) commandEnded()
    termination
  }

  /** As [commandEnds], after the application was told. */
  fun commandEnded(): Unit = state.withLock { commands-- }

  /** As [end], for a look, which leaves the end to a command that is under way. */
  fun endUnlessCommanded(reason: String, final: Boolean, look: Long, now: Instant): Termination? =
    state.withLock { if (commands > 0) null else end(reason, final, look, now) }

  /**
   * Ends the task here. From now on no handler is called for it.
   *
   * @param reason of the termination, as in [TaskInformation]
   * @param final whether the job can never be active again
   * @param look the last one that has begun
   * @return what the application has to be told, for exactly one caller, and `null` for every other. While the handler of the task runs it is `null` as well, and [handlerDone] returns it.
   */
  fun end(reason: String, final: Boolean, look: Long, now: Instant): Termination? = state.withLock {
    if (forgotten) return null
    val before = end
    end = End(final || before?.final == true, now)
    since = look
    misses = 0
    seen = null
    if (before != null) return null
    owed = null
    val registered = repository.deactivateSubscriptionForTask(taskId)
    // Without a delivery of the adapter's own, that of the application may have registered the task.
    val task = delivered ?: registered?.let { DeliveredTask(it, TaskInformation(taskId, emptyMap())) } ?: return null
    val termination = Termination(task, reason)
    if (!handling) return termination
    untold = termination
    null
  }

  /** Whether the task waits out a pause at this [look]. */
  fun isPaused(look: Long): Boolean = state.withLock { look < offeredAt }

  /**
   * Whether the application has to hear of the task, and why. From here on that is owed until [handlerReturned] says that it was done.
   *
   * @param subscription the one whose handler gets it. Another one than before gets the task as a new one.
   * @param assignee who the look found the task assigned to
   * @return the reason, as in [TaskInformation], or `null` when there is nothing to tell
   */
  fun due(subscription: TaskSubscriptionHandle, assignee: String?): String? = state.withLock {
    if (isOver) return null
    // Two subscriptions can be equal, and each is one of its own.
    val new = delivered?.subscription !== subscription
    val reason = when {
      new || owed == TaskInformation.CREATE -> TaskInformation.CREATE
      delivered?.information?.meta?.get(ASSIGNEE) != assignee -> TaskInformation.ASSIGN
      else -> owed ?: TaskInformation.UPDATE.takeIf { changed }
    }
    // Before the payload is read. What changes after this is told by the next look.
    if (reason != null) changed = false
    if (chosen !== subscription) {
      failures = 0
      offeredAt = 0
    }
    chosen = subscription
    reason.also { owed = it }
  }

  /** The names whose copy in the job is not to be shown, also when one of them is set again: then the row has it. */
  val deletedNames: Set<String> get() = state.withLock { deleted.toSet() }

  /**
   * A command of the application changed the payload.
   *
   * @param removed the names that were deleted
   * @param certain whether the engine said that it did it. Otherwise it is told only when a later look finds a difference.
   * @param settledAt when every node of the engine has seen the change
   */
  fun payloadChanged(removed: Set<String>, certain: Boolean, settledAt: Instant): Unit = state.withLock {
    deleted += removed
    if (certain) changed = true
    checkAt = settledAt
  }

  /** Whether the payload has to be read once more because of a change. */
  fun isCheckDue(now: Instant): Boolean = state.withLock { checkAt?.let { now >= it } == true }

  /** The payload was read, by a request that was sent at [asked]. */
  fun payloadRead(asked: Instant): Unit = state.withLock { if (isCheckDue(asked)) checkAt = null }

  /** Whether the handler was given another payload than this one. */
  fun isNews(payload: Map<String, Any?>): Boolean = state.withLock { digestOf(payload) != shown }

  /** The handler is about to be called with [task] and the [payload], for this [reason]. `false` when it must not be any more. */
  fun begin(task: DeliveredTask, payload: Map<String, Any?>, reason: String): Boolean = state.withLock {
    if (isOver) return false
    delivered = task
    owed = reason
    shown = digestOf(payload)
    handling = true
    repository.activateSubscriptionForTask(taskId, task.subscription)
    true
  }

  /** The handler got what was owed. */
  fun handlerReturned(): Unit = state.withLock {
    owed = null
    failures = 0
  }

  /** As [failed], for a handler that threw. `null` when the task has ended meanwhile, and then nothing is owed. */
  fun handlerFailed(look: Long): Long? = state.withLock { if (isOver) null else failed(look) }

  /** The handler runs no more, however it ended. What the application has to be told now, because the task ended meanwhile. */
  fun handlerDone(): Termination? = state.withLock {
    handling = false
    untold.also { untold = null }
  }

  /**
   * The delivery failed at this [look]. It is still owed, and the task is offered again at the next look, then after two more, and so on: the pause doubles up to
   * [LONGEST_PAUSE] looks.
   *
   * @return for how many looks it waits
   */
  fun failed(look: Long): Long = state.withLock {
    val pause = minOf(1L shl minOf(failures++, 30), LONGEST_PAUSE)
    offeredAt = look + pause
    pause
  }

  /** The delivery has stopped. Nobody is told anything of the task any more. */
  fun forget(): Unit = state.withLock {
    if (forgotten) return
    forgotten = true
    untold = null
    if (isOpen) repository.deactivateSubscriptionForTask(taskId)
  }

  internal companion object {
    /** With a look every five seconds that is a little more than five minutes. */
    const val LONGEST_PAUSE = 64L

    /** How many complete looks in a row have to be without an ended task until it is forgotten. */
    const val FORGOTTEN_AFTER = 2
  }
}

/** What a list says of a task: it is open, or it ended and the list means nothing, or it ended and its job may be active again. */
internal enum class Listed { OPEN, IGNORED, DOUBTFUL }

/** The end of a [task], to be told to the application. */
internal class Termination(val task: DeliveredTask, val reason: String)
