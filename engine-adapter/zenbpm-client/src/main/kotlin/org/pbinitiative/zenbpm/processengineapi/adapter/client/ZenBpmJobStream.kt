/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import io.github.oshai.kotlinlogging.KotlinLogging
import io.grpc.CallOptions
import io.grpc.ClientCall
import io.grpc.Grpc
import io.grpc.InsecureChannelCredentials
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.TlsChannelCredentials
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.JobStreamState
import org.pbinitiative.zenbpm.processengineapi.adapter.client.api.WaitingJobRef
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.JobStreamRequest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.JobStreamResponse
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.StreamSubscriptionRequest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.WaitingJob
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.ZenBpmGrpc
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

/**
 * The one stream over which the engine delivers jobs. Everything else about a job goes over REST, see decision 5 in the repository's
 * DECISIONS.md.
 *
 * It opens again by itself, after a pause that doubles from one second to thirty, and subscribes every type again. When a call ends, the
 * engine gives up the locks of all jobs it delivered over it and delivers those that are still open again at once, here or to another
 * client. So a job can arrive a second time while somebody works on it: with a higher [WaitingJobRef.deliveryToken] and the same
 * [WaitingJobRef.attempt].
 *
 * The engine answers a call as soon as it has registered the client, and that answer is what "connected" means here. A client id that is
 * already connected is refused; after a broken connection this can be our own call, which the engine has not given up yet.
 *
 * Threads may share one stream.
 */
class ZenBpmJobStream internal constructor(
  private val configuration: ZenBpmClientConfiguration,
  private val variables: VariablesConverter,
  private val backoff: Backoff,
) : AutoCloseable {

  /** @param variables turns the variables of a job into a map */
  constructor(configuration: ZenBpmClientConfiguration, variables: VariablesConverter = JacksonVariablesConverter()) :
    this(configuration, variables, Backoff())

  private class Subscription(val lockDurationMs: Long, val maxActiveJobs: Int) {
    fun isLike(other: Subscription?) = lockDurationMs == other?.lockDurationMs && maxActiveJobs == other.maxActiveJobs
  }

  private class Outage(val since: Instant) {
    var attempts = 0
    var reason = ""
    var clientIdReported = false
  }

  private val channel: ManagedChannel = channel(configuration)

  // Its one thread begins with the first call and ends with close().
  private val timer = ScheduledThreadPoolExecutor(1) { Thread(it, "zenbpm-job-stream").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }

  // Guards everything below, and every use of a call but its cancellation. The listener is never called while it is held.
  private val lock = Any()
  private val subscriptions = LinkedHashMap<String, Subscription>()
  private var listener: ((WaitingJobRef) -> Unit)? = null
  private var call: Call? = null
  private var next: ScheduledFuture<*>? = null
  private var outage: Outage? = null
  private var failures = 0
  private var closed = false

  val state: JobStreamState
    get() = synchronized(lock) {
      when {
        closed -> JobStreamState.Closed
        listener == null -> JobStreamState.NotOpened
        else -> outage?.let { JobStreamState.Down(it.since, it.attempts, it.reason) }
          ?: if (call?.connectedAt != null) JobStreamState.Connected else JobStreamState.Connecting
      }
    }

  /**
   * Opens the stream and returns at once; [state] tells when the engine took it.
   *
   * @param listener gets each job, on a thread of gRPC and one job after the other. It must not block, since the next job and the end of the
   *   call wait for it: hand the job over to another thread. What it throws is logged, and the job comes again when its lock lapsed. A
   *   job can still arrive shortly after its type was unsubscribed, and one that is just being handed over while [close] returns.
   */
  fun open(listener: (WaitingJobRef) -> Unit) = synchronized(lock) {
    check(!closed) { "The job stream was closed." }
    check(this.listener == null) { "The job stream is already open." }
    this.listener = listener
    connect()
  }

  /**
   * Subscribes a job type, or replaces the subscription it has. Before [open] it is remembered, and sent when the engine takes the call.
   *
   * The jobs already delivered keep the locks they have. The engine lowers both values to its own maximum and does not say so.
   *
   * @param lockDuration how long a job is locked for this client. A fraction of a millisecond is rounded up.
   * @param maxActiveJobs how many jobs of the type this client may hold at once. The engine counts one until it is completed, failed or
   *   its lock lapsed.
   */
  fun subscribe(jobType: String, lockDuration: Duration, maxActiveJobs: Int) {
    require(jobType.isNotBlank()) { "The engine subscribes by job type, and none was given." }
    require(lockDuration > Duration.ZERO) { "The lock duration $lockDuration for the job type '$jobType' is not positive." }
    require(maxActiveJobs > 0) { "$maxActiveJobs active jobs were asked for of the job type '$jobType'." }
    val subscription = Subscription(lockDuration.plusNanos(999_999).toMillis(), maxActiveJobs)
    synchronized(lock) {
      check(!closed) { "The job stream was closed." }
      if (subscription.isLike(subscriptions.put(jobType, subscription))) return
      call?.send(subscribeRequest(jobType, subscription))
    }
  }

  /** Ends the subscription of a job type. The jobs already delivered stay locked for this client. */
  fun unsubscribe(jobType: String): Unit = synchronized(lock) {
    if (subscriptions.remove(jobType) != null) {
      call?.send(request(jobType, StreamSubscriptionRequest.Type.TYPE_UNSUBSCRIBE).build())
    }
  }

  /** Ends the stream. The engine gives up the locks of its jobs and delivers those that are open to another client. */
  override fun close() {
    synchronized(lock) {
      if (closed) return
      closed = true
      timer.shutdownNow()
      call = null
    }
    // cancels the call as well
    channel.shutdownNow()
    try {
      channel.awaitTermination(5, TimeUnit.SECONDS)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
    }
  }

  // The functions from here to 'lost' are called with the lock held, or take it.

  private fun connect() {
    val opened = Call()
    call = opened
    opened.start()
    subscriptions.forEach { (type, subscription) -> opened.send(subscribeRequest(type, subscription)) }
    later(backoff.headersWithin) {
      if (call === opened && opened.connectedAt == null) {
        val reason = "the engine did not take the call within ${backoff.headersWithin}"
        opened.cancel(reason)
        lost(opened, reason)
      }
    }
  }

  private fun connected(opened: Call) = synchronized(lock) {
    if (call !== opened) return
    opened.connectedAt = Instant.now()
    val ended = outage
    outage = null
    if (ended == null) {
      logger.info { "PROCESS-ENGINE-ZENBPM-003: The job stream to ${configuration.grpcAddress} is open, subscribed to ${subscriptions.keys}." }
    } else {
      logger.info {
        "PROCESS-ENGINE-ZENBPM-004: The job stream to ${configuration.grpcAddress} is back after ${Duration.between(ended.since, opened.connectedAt).toMillis()} ms, " +
          "subscribed to ${subscriptions.keys}."
      }
    }
  }

  private fun received(from: Call, response: JobStreamResponse) {
    val receivedAt = Instant.now()
    if (response.hasError()) refused(from, response.error.message) else if (response.hasJob()) handOver(from, response.job, receivedAt)
  }

  private fun refused(from: Call, text: String) = synchronized(lock) {
    if (call !== from) return
    // The stream sends nothing but subscriptions, and the engine names the type only in its text. So all are sent again.
    logger.error {
      "PROCESS-ENGINE-ZENBPM-006: The engine refused to change a subscription of the job stream, and the stream is opened again: " +
        configuration.withoutSecrets(text)
    }
    val reason = "the engine refused to change a subscription"
    from.cancel(reason)
    lost(from, reason)
  }

  private fun handOver(from: Call, job: WaitingJob, receivedAt: Instant) {
    synchronized(lock) { from.delivered = true }
    try {
      val ref = job.toRef(receivedAt)
      // Asked last, because reading the variables takes its time. The end of its call gave the job back to the engine.
      val receiver = synchronized(lock) { listener.takeIf { call === from } }
      if (receiver == null) {
        logger.debug { "PROCESS-ENGINE-ZENBPM-005: Job ${job.key} arrived over a call that has ended, and is left to its next delivery." }
      } else {
        receiver(ref)
      }
    } catch (e: Throwable) {
      // Thrown on, it would end the call, and with it the locks of all other jobs, once a second. An Error is no exception to that: gRPC
      // would swallow it, and here it is logged.
      logger.error(e) { "PROCESS-ENGINE-ZENBPM-007: Job ${job.key} of type '${job.type}' was not taken over. It comes again when its lock lapsed." }
    }
  }

  private fun ended(ended: Call, status: Status) = synchronized(lock) {
    if (call !== ended) return
    // The status of every error the engine ends a call with. It reads the client id before it answers anything.
    val refused = ended.connectedAt == null && status.code == Status.Code.UNKNOWN
    val reason = if (status.isOk) "the engine ended the call" else
      configuration.withoutSecrets(listOfNotNull(status.code, status.description, status.cause?.message).joinToString(": "))
    lost(ended, reason, refused)
  }

  private fun lost(ended: Call, reason: String, clientIdRefused: Boolean = false) {
    call = null
    val connectedAt = ended.connectedAt
    if (ended.delivered || connectedAt != null && connectedAt + backoff.stableAfter <= Instant.now()) failures = 0
    failures++
    val first = outage == null
    val outage = outage ?: Outage(Instant.now()).also { outage = it }
    outage.reason = reason
    if (connectedAt == null) outage.attempts++
    val pause = backoff.pause(failures)
    if (clientIdRefused && !outage.clientIdReported) {
      outage.clientIdReported = true
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-008: The engine at ${configuration.grpcAddress} refused the job stream of the client id '${configuration.clientId}' ($reason). " +
          "Another application instance uses the same id, or the engine has not noticed yet that the last stream of this one broke. " +
          "The stream is opened again until it is taken."
      }
    } else if (first) {
      logger.warn {
        "PROCESS-ENGINE-ZENBPM-009: The job stream to ${configuration.grpcAddress} is down ($reason). No job arrives until it is back. It is opened again in ${pause.toMillis()} ms."
      }
    } else {
      logger.debug { "PROCESS-ENGINE-ZENBPM-010: The job stream to ${configuration.grpcAddress} is still down ($reason). It is opened again in ${pause.toMillis()} ms." }
    }
    next?.cancel(false)
    next = later(pause) {
      // The channel has a backoff of its own, up to two minutes, which would hold this attempt back.
      channel.resetConnectBackoff()
      connect()
    }
  }

  private fun later(delay: Duration, action: () -> Unit): ScheduledFuture<*> =
    timer.schedule({ synchronized(lock) { if (!closed) action() } }, delay.toNanos(), TimeUnit.NANOSECONDS)

  private fun subscribeRequest(jobType: String, subscription: Subscription): JobStreamRequest =
    request(jobType, StreamSubscriptionRequest.Type.TYPE_SUBSCRIBE, subscription).build()

  private fun request(jobType: String, type: StreamSubscriptionRequest.Type, subscription: Subscription? = null): JobStreamRequest.Builder {
    val content = StreamSubscriptionRequest.newBuilder().setJobType(jobType).setType(type)
    subscription?.let { content.setLockDurationMs(it.lockDurationMs).setMaxActiveJobs(it.maxActiveJobs) }
    return JobStreamRequest.newBuilder().setSubscription(content)
  }

  private fun WaitingJob.toRef(receivedAt: Instant) = WaitingJobRef(
    key = key,
    type = type,
    processInstanceKey = instanceKey,
    elementId = elementId,
    elementType = elementType,
    listenerEventType = listenerEventType.ifEmpty { null },
    inputVariables = if (inputVariables.isEmpty) emptyMap() else variables.fromJson(inputVariables.toStringUtf8()),
    headers = headersMap.toMap(),
    createdAt = Instant.ofEpochMilli(createdAt),
    retries = retries,
    attempt = attempt,
    // Zero is what a client reads that does not look whether the field is there, and no delivery has it.
    deliveryToken = deliveryToken.takeIf { it != 0L },
    lockUntil = Instant.ofEpochMilli(lockUntil),
    receivedAt = receivedAt,
  )

  /** One call. Sending needs the lock, because gRPC's calls are not safe for concurrent use; only [cancel] is. */
  private inner class Call : ClientCall.Listener<JobStreamResponse>() {

    private val call = channel.newCall(ZenBpmGrpc.getJobStreamMethod(), CallOptions.DEFAULT)

    var connectedAt: Instant? = null
    var delivered = false

    fun start() {
      call.start(this, headers(configuration))
      call.request(1)
    }

    fun send(request: JobStreamRequest) = call.sendMessage(request)

    fun cancel(reason: String) = call.cancel(reason, null)

    override fun onHeaders(headers: Metadata) = connected(this)

    override fun onMessage(message: JobStreamResponse) {
      received(this, message)
      synchronized(lock) { call.request(1) }
    }

    override fun onClose(status: Status, trailers: Metadata) = ended(this, status)
  }

  private companion object {

    val CLIENT_ID: Metadata.Key<String> = key("client_id")

    fun key(name: String): Metadata.Key<String> = Metadata.Key.of(name.lowercase(), Metadata.ASCII_STRING_MARSHALLER)

    fun headers(configuration: ZenBpmClientConfiguration) = Metadata().apply {
      configuration.headers.forEach { (name, value) -> put(key(name), value) }
      put(CLIENT_ID, configuration.clientId)
    }

    fun channel(configuration: ZenBpmClientConfiguration): ManagedChannel {
      ProtobufRuntimeCheck.requireCompatibleRuntime()
      val credentials = if (configuration.grpcPlaintext) InsecureChannelCredentials.create() else TlsChannelCredentials.create()
      return Grpc.newChannelBuilder(configuration.grpcAddress, credentials)
        // The engine ends a connection that is pinged more often than every five minutes, gRPC's default for a server.
        .keepAliveTime(330, TimeUnit.SECONDS)
        .keepAliveTimeout(20, TimeUnit.SECONDS)
        // A job carries the variables of its scope, which nothing bounds. One above a limit would end the call, and come again.
        .maxInboundMessageSize(Int.MAX_VALUE)
        .build()
    }
  }
}
