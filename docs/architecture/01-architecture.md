# 01. Proposed architecture

Proposed on 2026-12-13. Nothing here exists yet. D*n* points to
[02-design-decisions.md](02-design-decisions.md), G*n* to [03-deviations-and-gaps.md](03-deviations-and-gaps.md).

## 1. The adapter in one picture

```mermaid
flowchart LR
  subgraph app[Application]
    code[Process application code]
    worker[process-engine-worker, optional]
  end
  subgraph adapter[process-engine-adapters-zenbpm]
    starter[zenbpm-spring-boot-starter]
    core[zenbpm-core]
    client[zenbpm-client]
  end
  subgraph engine[ZenBPM]
    rest[REST /v1]
    grpc[gRPC JobStream]
  end
  code -->|Process Engine API| core
  worker -->|Process Engine API| core
  starter --> core
  core --> client
  client -->|commands, reads, polling| rest
  client <-->|subscriptions, pushed jobs| grpc
```

The application sees only the Process Engine API. `zenbpm-core` turns API commands into engine calls and engine
jobs into task deliveries. `zenbpm-client` is the only module that knows HTTP and gRPC.

## 2. Modules

| Module | Artifact | Contents | Depends on |
|---|---|---|---|
| `engine-adapter/zenbpm-client` | `process-engine-adapter-zenbpm-client` | REST client, job stream, error classification, DTOs, pinned `api.yaml` and `zenbpm.proto` | JDK HTTP client, Jackson, gRPC |
| `engine-adapter/zenbpm-core` | `process-engine-adapter-zenbpm-core` | the API implementations, delivery, lock keeper, enrichment | `zenbpm-client`, `process-engine-api`, `process-engine-api-impl` |
| `engine-adapter/zenbpm-spring-boot-starter` | `process-engine-adapter-zenbpm-spring-boot-starter` | properties, auto-configuration, lifecycle bindings, health | `zenbpm-core`, `process-engine-api-lifecycle-spring-boot` |
| `engine-adapter/zenbpm-testing` | `process-engine-adapter-zenbpm-testing` | `ProcessTestInitializer` with qualifier `zenbpm`, query and assert APIs, the engine container | `zenbpm-core`, `process-engine-api-testing-core`, Testcontainers |
| `engine-adapter/adapter-testing` | not published | shared fixtures for the adapter's own tests | test libraries |
| `bom` | `process-engine-adapter-zenbpm-bom` | versions of the published artifacts | |
| `examples/java-common-fixture`, `examples/java-zenbpm` | not published | the example application of the Camunda 8 adapter, on ZenBPM | starter |

The client is a module of its own because it knows the engine and nothing of the Process Engine API, and a later
Quarkus extension uses it as it is. It stays in this repository: there is no client library shared with the
VanillaBP adapter (answer to question 14).

Packages: `org.pbinitiative.zenbpm.processengineapi.adapter` with sub-packages `client`, `process`, `correlation`,
`deploy`, `decision`, `task`, `springboot`, `testing` (D2).

## 3. Classes

### zenbpm-client

| Class | Responsibility |
|---|---|
| `ZenBpmRestClient` | one method per endpoint of [analysis 01, section 2](../analysis/01-zenbpm-capabilities.md); returns DTOs; throws `ZenBpmException` |
| `ZenBpmJobStream` | opens the stream with a client id, sends subscriptions, hands pushed jobs to a listener, reconnects, re-subscribes |
| `ZenBpmErrors` | turns status, method and path into `Gone`, `NotWaiting`, `LockLost`, `Permanent` or `Repeatable` (D7) |
| `ZenBpmCommandRetry` | repeats a repeatable command within a time limit |
| `ZenBpmEngineWait` | waits for readiness, reads the engine's commit, warns when it is not the tested one (D6) |
| `ZenBpmClientConfiguration` | addresses, timeouts, client id, TLS switches |
| DTOs under `client.api` | `JobRef`, `WaitingJobRef`, `ProcessInstanceRef`, `ProcessDefinitionRef`, `Page`, `JobFailure`, `DecisionResult` |

### zenbpm-core

| Class | Implements | Engine calls |
|---|---|---|
| `StartProcessApiImpl` | `StartProcessApi` | `POST /process-instances`, `GET /process-definitions`, `POST /modify/start-process-instance`, `POST /messages` |
| `CorrelationApiImpl` | `CorrelationApi` | `POST /messages` |
| `SignalApiImpl` | `SignalApi` | none; refuses (D26) |
| `DeploymentApiImpl` | `DeploymentApi` | `POST /process-definitions`, `POST /dmn-resource-definitions` |
| `EvaluateDecisionApiImpl` | `EvaluateDecisionApi` | `POST /decision-definitions/{id}/evaluate` |
| `ZenBpmTaskSubscriptionApiImpl` | `TaskSubscriptionApi`, extends `AbstractTaskSubscriptionApiImpl` | tells the two deliveries about new and removed subscriptions |
| `SubscribingServiceTaskDelivery` | | stream subscriptions; fail-back of unmatched jobs |
| `PullUserTaskDelivery` | `RefreshableDelivery` | `GET /jobs` |
| `JobEnricher` | | `GET /process-instances/{key}`, `GET /jobs/{key}`; cache (D11, D12) |
| `JobLockKeeper` | | `POST /jobs/{key}/extend-lock` (D9) |
| `ZenBpmServiceTaskCompletionApiImpl` | `ServiceTaskCompletionApi` | `POST /jobs/{key}/complete`, `POST /jobs/{key}/fail` |
| `ZenBpmUserTaskCompletionApiImpl` | `UserTaskCompletionApi` | the same two calls |
| `ZenBpmUserTaskModificationApiImpl` | `UserTaskModificationApi` | `POST /jobs/{key}/assign`, `PATCH` and `DELETE` of instance variables |
| `TaskInformationExtensions` | | maps a job to `TaskInformation` ([analysis 02, section 8](../analysis/02-api-requirements-mapping.md)) |

### zenbpm-spring-boot-starter

| Class | Responsibility |
|---|---|
| `ZenBpmAdapterProperties` | the configuration of section 7 |
| `ZenBpmAdapterConditions` | adapter enabled; delivery strategy conditions |
| `ZenBpmClientAutoConfiguration` | `ZenBpmRestClient`, `ZenBpmJobStream` from the properties |
| `ZenBpmAdapterAutoConfiguration` | the API beans, named `zenbpm-start-process-api` and so on; `InMemSubscriptionRepository` if none is present |
| `SubscribingServiceTaskDeliveryBinding` | opens the stream at `RUNNING`, closes it at `STOPPING` |
| `ScheduledUserTaskDeliveryBinding` | schedules looks at `RUNNING`, cancels at `STOPPING` |
| `ZenBpmHealthIndicator` | engine reachable, stream connected |

### zenbpm-testing

| Class | Responsibility |
|---|---|
| `ZenBpmProcessTestInitializer` | registered through `ServiceLoader`; qualifier `zenbpm` |
| `ZenBpmProcessTestContext` | builds the client, the APIs and the deliveries against a running engine |
| `ZenBpmEngineContainer` | the pinned image in Testcontainers, in the engine's test mode (ported from `EngineUnderTest`) |
| `ZenBpmTimeTravel` | `timePasses` through `POST /system/v1/timers/advance` (D33) |
| `ZenBpmQueryApi`, `ZenBpmAssertApi`, `ZenBpmPayloadApi` | the testing interfaces over REST reads |

## 4. Run-time flows

### 4.1 Start by definition

```mermaid
sequenceDiagram
  participant A as Application
  participant S as StartProcessApiImpl
  participant R as ZenBpmRestClient
  participant E as ZenBPM
  A->>S: startProcess(StartProcessByDefinitionCmd)
  S->>S: ensureSupported(restrictions)
  S->>R: startInstance(bpmnProcessId, variables, businessKey)
  R->>E: POST /process-instances
  E-->>R: 201 instance
  R-->>S: ProcessInstanceRef
  S-->>A: ProcessInformation(instanceId = key)
```

The engine runs the instance until it waits or ends before it answers. A service task right after the start
event may be pushed on the stream before `startProcess` has returned.

### 4.2 Service task: delivery to completion

```mermaid
sequenceDiagram
  participant E as ZenBPM
  participant J as ZenBpmJobStream
  participant D as SubscribingServiceTaskDelivery
  participant N as JobEnricher
  participant K as JobLockKeeper
  participant H as TaskHandler
  participant C as ServiceTaskCompletionApi
  E-->>J: WaitingJob (locked)
  J->>D: onJob
  D->>N: enrich(job)
  N->>E: GET /process-instances/{key} (cached)
  D->>D: find subscription whose restrictions match
  alt a subscription matches
    D->>K: keep(job)
    D->>H: accept(TaskInformation, payload)
    Note over K,E: extend-lock at half the lock time, until completion or the maximum
    H->>C: completeTask(CompleteTaskCmd)
    C->>E: POST /jobs/{key}/complete (payload)
    C->>K: release(job)
    C->>H: termination(reason = complete)
  else none matches
    D->>E: POST /jobs/{key}/fail (retries unchanged, short backoff)
  end
```

The handler may return before the task is completed; the application may complete it minutes later from another
thread. That is why the lock is kept by the adapter and not by the handler call (D9).

If the handler throws, the adapter fails the job with one retry less, as the Camunda 8 adapter does, and calls
the termination handler with reason `delete`.

### 4.3 User tasks: one look

```mermaid
sequenceDiagram
  participant T as Scheduler
  participant P as PullUserTaskDelivery
  participant E as ZenBPM
  participant H as TaskHandler
  T->>P: refresh()
  loop each configured job type, each page
    P->>E: GET /jobs?jobType=…&state=active
  end
  P->>P: keep USER_TASK jobs without listenerEventType
  loop each job
    alt not delivered before and a subscription matches
      P->>H: accept(reason = create)
    else delivered, assignee changed
      P->>H: accept(reason = assign)
    else delivered, unchanged
      Note over P: nothing
    end
  end
  loop each delivered task not seen in this look
    P->>H: termination(reason = delete)
  end
```

The poller compares each look with the tasks it delivered. It does not need the `terminated` list: a delivered
task that is no longer active is gone, whatever ended it. A task completed through this adapter has already been
removed from the delivered set by the completion API.

Unlike the Camunda 8 poller, an unchanged task is not delivered again on every look (D17).

### 4.4 Correlating a message

```mermaid
sequenceDiagram
  participant A as Application
  participant C as CorrelationApiImpl
  participant E as ZenBPM
  A->>C: correlateMessage(CorrelateMessageCmd)
  C->>E: POST /messages (name, key, variables)
  alt 201, outcome correlated
    C-->>A: Empty
  else 201, outcome started
    C->>C: warn: nothing waited, a new instance was started (G7)
    C-->>A: Empty
  else 404, retry window open
    C->>E: POST /messages, again after a pause
  else 404, window closed
    C-->>A: failed future: NoMatchingSubscriptionException
  end
```

### 4.5 Startup and shutdown

| Lifecycle phase | What the adapter does |
|---|---|
| `INFRASTRUCTURE_READY` | builds the client; waits for the engine to be ready; logs the engine's commit |
| `SUBSCRIPTION_REGISTRATION` | the application registers its subscriptions; nothing is delivered yet |
| `RUNNING` | opens the stream and subscribes each job type; schedules the first look |
| `STOPPING` | cancels the looks; unsubscribes; stops the lock keeper; closes the stream. Locks lapse in the engine and the jobs are pushed to another client. |

A subscription added after `RUNNING` is sent on the open stream at once.

## 5. Threads

| Thread or pool | Work | Size |
|---|---|---|
| gRPC executor | receives pushed jobs, hands them to the delivery pool | gRPC default |
| delivery pool | enrichment, matching, the handler call | `service-tasks.max-active-jobs` |
| lock keeper | one scheduled thread; extension calls go to the delivery pool | 1 |
| user-task scheduler | one look at a time; a look that overruns skips the next | 1 |
| command calls | on `CompletableFuture.supplyAsync` with the adapter's executor, not the common pool | shared with the delivery pool |

Virtual threads are an option on JVM 21 and later; the baseline is JVM 17 (D1).

## 6. Failure handling

| Situation | Classification | Adapter behaviour |
|---|---|---|
| `503`, `502`, `500`, timeout, connection refused | repeatable | repeat within `engine.command-retry-time`, then fail the future |
| `400`, `413`, `415`; `404` or `409` on a start | permanent | fail the future at once |
| `404` on a job; `409` on complete or fail | the job is gone | release the lock keeper, call the termination handler with `delete`, fail the future |
| `409` on extend-lock | the lock is lost | stop extending; call the termination handler with `delete`; a later completion is still sent, since the engine accepts it |
| `404` on a message | nothing waits | D25 |
| stream broken | | reconnect after 1 s, doubling to 30 s, with jitter; re-send every subscription; jobs locked before the break are pushed again when their lock lapses |
| a job is pushed a second time while the first delivery is still open | | the lock was lost; the first delivery is terminated with `delete`, the second is delivered |

A handler must expect to see a task more than once (G15).

## 7. Configuration

Prefix `dev.bpm-crafters.process-api.adapter.zenbpm` (D30; settled by the answer to question 12).

| Property | Default | Meaning |
|---|---|---|
| `enabled` | must be set | turns the adapter on |
| `engine.rest-address` | `http://localhost:8080` | base address of the REST API, without `/v1` |
| `engine.grpc-address` | `localhost:9090` | address of the stream |
| `engine.grpc-plaintext` | `true` | `false` for TLS at a proxy |
| `engine.client-id` | host name plus a random suffix | identifies this application instance on the stream; must be unique |
| `engine.request-timeout` | `PT10S` | per REST call |
| `engine.command-retry-time` | `PT30S` | how long a repeatable command is repeated |
| `engine.headers.*` | none | fixed headers on every call, for a proxy that authenticates |
| `service-tasks.delivery-strategy` | required | `SUBSCRIPTION` or `CUSTOM` |
| `service-tasks.max-active-jobs` | `32` | per job type; sent as `max_active_jobs` |
| `service-tasks.lock-time-in-seconds` | `300` | sent as `lock_duration_ms`; overridden per subscription by `workerLockDurationInMilliseconds` |
| `service-tasks.max-lock-time` | `PT1H` | how long the adapter keeps extending a lock for an open task |
| `service-tasks.retry-timeout-in-seconds` | `5` | backoff when a handler throws and when a job is failed without a backoff |
| `user-tasks.delivery-strategy` | required | `SCHEDULED` polls; `CUSTOM` creates no delivery and leaves it to the application; `DISABLED` does not poll and refuses subscriptions for user tasks (D17) |
| `user-tasks.schedule-delivery-fixed-rate-in-seconds` | `5` | time between looks |
| `user-tasks.job-types` | `user-task-type` | the job types that are user tasks |
| `correlation.retry-window` | `PT0S` | how long a `404` on a correlation is repeated |

Names and defaults follow `C8AdapterProperties` where a counterpart exists.

Each property can be set as an environment variable by Spring Boot's rule: dots become underscores, dashes are
dropped, upper case. `user-tasks.delivery-strategy` is
`DEV_BPMCRAFTERS_PROCESSAPI_ADAPTER_ZENBPM_USERTASKS_DELIVERYSTRATEGY`.

## 8. Tests

| Level | Where | Against |
|---|---|---|
| Unit | `zenbpm-client`, `zenbpm-core` | mocked client; a local gRPC server for the stream's reconnect logic |
| Engine integration | `zenbpm-client`, `zenbpm-core`, starter | the pinned engine in Testcontainers |
| Contract | `zenbpm-testing` | the six suites, with models under `contract/zenbpm/` |
| Example | `examples/java-zenbpm` | the example's scenario tests on the pinned engine |

The engine container starts once per test JVM. Tests use unique process ids and business keys instead of a clean
engine. A test that moves timers runs on its own, because the call moves the timers of the whole engine. A nightly
job runs the engine integration and contract tests against the `dev` image and may fail without failing the build;
it starts once the engine's `main`, which that image follows, contains the pinned changes.
