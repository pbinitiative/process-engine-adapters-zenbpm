/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.springboot

import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmClientConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ServiceTaskDeliveryConfiguration
import org.pbinitiative.zenbpm.processengineapi.adapter.task.UserTaskDeliveryStrategy
import org.pbinitiative.zenbpm.processengineapi.adapter.task.ZenBpmTaskSubscriptionApiImpl
import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.InetAddress
import java.time.Duration
import java.util.UUID

/**
 * The configuration of the ZenBPM adapter. A value that cannot work is refused when the application starts, with the name of its property.
 *
 * None of these is a data class: [Engine.headers] holds secrets, which a generated `toString` would print. What an IDE offers is in
 * `META-INF/spring-configuration-metadata.json`, which is written by hand; a test compares the two.
 *
 * A time is written as `20s` or `PT20S`. Spring Boot takes a bare number for milliseconds.
 *
 * @property enabled switches the adapter on. Without it there is no bean of the adapter.
 */
@ConfigurationProperties(ZenBpmAdapterProperties.PREFIX)
class ZenBpmAdapterProperties(
  val enabled: Boolean = false,
  val engine: Engine = Engine(),
  val serviceTasks: ServiceTasks = ServiceTasks(),
  val userTasks: UserTasks = UserTasks(),
  val correlation: Correlation = Correlation(),
) {

  /**
   * Where the engine is, and how the adapter talks to it.
   *
   * @property restAddress base address of the REST API, without `/v1`
   * @property grpcAddress address of the job stream, as `host:port`
   * @property grpcPlaintext `false` for TLS, which a proxy in front of the engine offers
   * @property clientId names this application instance on the job stream. Two instances must not have the same one, for the engine refuses the second. Without
   *   one it is the name of the host and a random suffix.
   * @property requestTimeout how long one REST call may take
   * @property commandRetryTime how long a call that is safe to repeat is repeated while the engine cannot be asked, see decision 7 in the repository's
   *   DECISIONS.md
   * @property startupWait how long the start of the application waits for the engine. Zero asks once.
   * @property headers fixed headers for every call, for a proxy that authenticates. Their values are secrets and appear in no text of the adapter. Write
   *   the names into a file: an environment variable has no place for their case and their dashes.
   */
  class Engine(
    val restAddress: String = "http://localhost:8080",
    val grpcAddress: String = "localhost:9090",
    val grpcPlaintext: Boolean = true,
    val clientId: String? = null,
    val requestTimeout: Duration = Duration.ofSeconds(10),
    val commandRetryTime: Duration = Duration.ofSeconds(30),
    val startupWait: Duration = Duration.ofMinutes(1),
    val headers: Map<String, String> = emptyMap(),
  ) {

    init {
      // Each on its own, so that the message names the one that is wrong.
      checking("engine.rest-address") { ZenBpmClientConfiguration(restAddress, VALID_GRPC_ADDRESS, "client") }
      checking("engine.grpc-address") { ZenBpmClientConfiguration(VALID_REST_ADDRESS, grpcAddress, "client") }
      clientId?.let { checking("engine.client-id") { ZenBpmClientConfiguration(VALID_REST_ADDRESS, VALID_GRPC_ADDRESS, it) } }
      checking("engine.request-timeout") { ZenBpmClientConfiguration(VALID_REST_ADDRESS, VALID_GRPC_ADDRESS, "client", requestTimeout = requestTimeout) }
      checking("engine.headers") { ZenBpmClientConfiguration(VALID_REST_ADDRESS, VALID_GRPC_ADDRESS, "client", headers = headers) }
      checking("engine.command-retry-time") { requireTime(commandRetryTime) }
      checking("engine.startup-wait") { requireTime(startupWait) }
    }

    /** Makes a client id when none is configured, and another one at each call. */
    internal fun clientConfiguration() =
      ZenBpmClientConfiguration(restAddress, grpcAddress, clientId ?: uniqueClientId(), grpcPlaintext, requestTimeout, headers)
  }

  /**
   * The delivery of service tasks.
   *
   * @property deliveryStrategy required
   * @property maxActiveJobs how many jobs of one type may run or wait for a thread
   * @property handlerThreads how many handlers run at once, over all job types
   * @property lockTimeInSeconds how long a job is locked at a time, unless a subscription asks for another time. The lock is extended while the task is open. It
   *   should be several times [Engine.requestTimeout].
   * @property maxLockTime how long a task may stay open before it is given up and delivered again
   * @property retryTimeoutInSeconds the pause after a failure that names none. Without it the `retryBackoff` of the model decides.
   * @property unmatchedMaxBackoff the longest pause of a job that no subscription accepts
   * @property shutdownGrace how long the stop of the application waits for handlers that still run and for commands about service tasks that are under way. The adapter can hold the end
   *   of the application for seven seconds more. A web server ends after that, with a time of its own (`spring.lifecycle.timeout-per-shutdown-phase`). Keep the sum below the time after
   *   which the application is killed, which in Kubernetes is 30 seconds.
   */
  class ServiceTasks(
    deliveryStrategy: ServiceTaskDeliveryStrategy? = null,
    val maxActiveJobs: Int = 32,
    val handlerThreads: Int = 32,
    val lockTimeInSeconds: Long = 300,
    val maxLockTime: Duration = Duration.ofHours(1),
    val retryTimeoutInSeconds: Long? = null,
    val unmatchedMaxBackoff: Duration = Duration.ofMinutes(1),
    val shutdownGrace: Duration = Duration.ofSeconds(20),
  ) {

    // Spring would report a parameter that must not be null with the name of the constructor.
    val deliveryStrategy: ServiceTaskDeliveryStrategy = required("service-tasks.delivery-strategy", deliveryStrategy)

    internal val retryTimeout: Duration? get() = retryTimeoutInSeconds?.let(Duration::ofSeconds)

    init {
      checking("service-tasks.max-active-jobs") { ServiceTaskDeliveryConfiguration(maxActiveJobs = maxActiveJobs) }
      checking("service-tasks.handler-threads") { ServiceTaskDeliveryConfiguration(handlerThreads = handlerThreads) }
      checking("service-tasks.lock-time-in-seconds") { ServiceTaskDeliveryConfiguration(lockTime = Duration.ofSeconds(lockTimeInSeconds)) }
      checking("service-tasks.max-lock-time") { ServiceTaskDeliveryConfiguration(maxLockTime = maxLockTime) }
      checking("service-tasks.retry-timeout-in-seconds") { ServiceTaskDeliveryConfiguration(retryTimeout = retryTimeout) }
      checking("service-tasks.unmatched-max-backoff") { ServiceTaskDeliveryConfiguration(unmatchedMaxBackoff = unmatchedMaxBackoff) }
      checking("service-tasks.shutdown-grace") { ServiceTaskDeliveryConfiguration(shutdownGrace = shutdownGrace) }
    }

    internal fun deliveryConfiguration() = ServiceTaskDeliveryConfiguration(
      lockTime = Duration.ofSeconds(lockTimeInSeconds),
      handlerThreads = handlerThreads,
      maxActiveJobs = maxActiveJobs,
      retryTimeout = retryTimeout,
      unmatchedMaxBackoff = unmatchedMaxBackoff,
      shutdownGrace = shutdownGrace,
      maxLockTime = maxLockTime,
    )
  }

  /**
   * The delivery of user tasks.
   *
   * @property deliveryStrategy required
   * @property scheduleDeliveryFixedRateInSeconds the time between two looks at the user tasks, from the end of one to the beginning of the next
   * @property jobTypes the job types that are user tasks. No subscription for service tasks may name one of them.
   */
  class UserTasks(
    deliveryStrategy: UserTaskDeliveryStrategy? = null,
    val scheduleDeliveryFixedRateInSeconds: Long = 5,
    val jobTypes: Set<String> = setOf(ZenBpmTaskSubscriptionApiImpl.DEFAULT_USER_TASK_JOB_TYPE),
  ) {

    val deliveryStrategy: UserTaskDeliveryStrategy = required("user-tasks.delivery-strategy", deliveryStrategy)

    internal val timeBetweenLooks: Duration get() = Duration.ofSeconds(scheduleDeliveryFixedRateInSeconds)

    init {
      checking("user-tasks.schedule-delivery-fixed-rate-in-seconds") {
        requireTime(timeBetweenLooks)
        require(scheduleDeliveryFixedRateInSeconds > 0) { "The time between two looks at the user tasks has to be a second at least." }
      }
      checking("user-tasks.job-types") {
        require(jobTypes.isNotEmpty() && jobTypes.none { it.isBlank() }) { "It needs one job type at least, and none may be blank." }
      }
    }
  }

  /**
   * The correlation of messages.
   *
   * @property retryWindow how long a message that nothing waits for is published again, for an application that may be faster than its process. It is off by default because
   *   it can do harm: each repetition is one message more, and can start an instance or leave one more failed instance behind, see decision 25 in the repository's
   *   DECISIONS.md.
   */
  class Correlation(val retryWindow: Duration = Duration.ZERO) {

    init {
      checking("correlation.retry-window") { requireTime(retryWindow) }
    }
  }

  companion object {
    const val PREFIX: String = "dev.bpm-crafters.process-api.adapter.zenbpm"

    private const val VALID_REST_ADDRESS = "http://localhost:8080"
    private const val VALID_GRPC_ADDRESS = "localhost:9090"
    private val LONGEST_TIME = Duration.ofDays(365)

    private fun requireTime(time: Duration) {
      require(!time.isNegative) { "The time $time is negative." }
      require(time <= LONGEST_TIME) { "The time $time is longer than ${LONGEST_TIME.toDays()} days." }
    }
  }
}

/** How service tasks reach the application. */
enum class ServiceTaskDeliveryStrategy {

  /** The engine pushes them over the job stream. */
  SUBSCRIPTION,

  /** The application brings a delivery of its own. The adapter accepts the subscriptions, opens no stream and delivers nothing. */
  CUSTOM;

  companion object {
    /** The property an application chooses the strategy with. */
    const val PROPERTY: String = "${ZenBpmAdapterProperties.PREFIX}.service-tasks.delivery-strategy"
  }
}

/** The name of the host helps a person who looks at the engine. A machine may not know its own, and a client id may have printable ASCII characters only. */
internal fun uniqueClientId(hostName: () -> String = { InetAddress.getLocalHost().hostName }): String {
  val host = runCatching(hostName).getOrNull().orEmpty().filter { it.isLetterOrDigit() && it < '\u0080' || it in ".-_" }
  return "${host.ifEmpty { "zenbpm-client" }}-${UUID.randomUUID().toString().take(8)}"
}
