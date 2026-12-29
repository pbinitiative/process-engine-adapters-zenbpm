/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client

import io.grpc.Grpc
import io.grpc.InsecureServerCredentials
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerServiceDefinition
import io.grpc.Status
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.ZenBpmGrpc
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.ErrorResult
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.JobStreamRequest
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.JobStreamResponse
import org.pbinitiative.zenbpm.processengineapi.adapter.client.grpc.Zenbpm.WaitingJob
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A gRPC server for what no engine can be made to do: to end a call, or to stay silent. Like the engine it takes a call by sending its
 * headers at once, unless [answer] does something else.
 */
internal class LocalJobStreamEngine(private val answer: (OpenCall) -> Unit = { it.take() }, port: Int = 0) : AutoCloseable {

  class OpenCall(private val call: ServerCall<JobStreamRequest, JobStreamResponse>, val headers: Metadata) {

    val requests: MutableList<JobStreamRequest> = CopyOnWriteArrayList()

    @Volatile
    var ended = false

    /** What was subscribed over this call, as `+type/lock in ms/cap`, and what was unsubscribed, as `-type`. */
    val subscriptions: List<String>
      get() = requests.map { it.subscription }.map { if (it.typeValue == 1) "+${it.jobType}/${it.lockDurationMs}/${it.maxActiveJobs}" else "-${it.jobType}" }

    @Synchronized
    fun take() = call.sendHeaders(Metadata())

    @Synchronized
    fun deliver(job: WaitingJob) = call.sendMessage(JobStreamResponse.newBuilder().setJob(job).build())

    @Synchronized
    fun refuseSubscription(text: String) =
      call.sendMessage(JobStreamResponse.newBuilder().setError(ErrorResult.newBuilder().setMessage(text)).build())

    @Synchronized
    fun end(status: Status) {
      ended = true
      call.close(status, Metadata())
    }
  }

  val calls: MutableList<OpenCall> = CopyOnWriteArrayList()

  private val server = Grpc.newServerBuilderForPort(port, InsecureServerCredentials.create())
    .addService(
      ServerServiceDefinition.builder(ZenBpmGrpc.getServiceDescriptor()).addMethod(ZenBpmGrpc.getJobStreamMethod()) { call, headers ->
        val open = OpenCall(call, headers)
        calls += open
        answer(open)
        call.request(Int.MAX_VALUE)
        object : ServerCall.Listener<JobStreamRequest>() {
          override fun onMessage(message: JobStreamRequest) {
            open.requests += message
          }

          override fun onCancel() {
            open.ended = true
          }
        }
      }.build()
    )
    .build()
    .start()

  val address = "localhost:${server.port}"

  override fun close() {
    server.shutdownNow()
  }

  companion object {

    fun job(key: Long, change: WaitingJob.Builder.() -> Unit = {}): WaitingJob = WaitingJob.newBuilder().setKey(key).setType("type").apply(change).build()
  }
}
