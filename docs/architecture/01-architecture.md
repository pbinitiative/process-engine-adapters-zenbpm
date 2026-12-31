# 01. Proposed architecture

Proposed on 2026-12-13. The modules exist since 2026-12-29 (E01); classes and flows exist once the story that builds them is
ticked off in the [plan](../plan/00-roadmap.md). D*n* points to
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
| `engine-adapter/zenbpm-testing` | `process-engine-adapter-zenbpm-testing` | `ProcessTestInitializer` with qualifier `zenbpm`, query, assert and payload APIs | `zenbpm-core`, `zenbpm-test-container`, `process-engine-api-testing-core` |
| `engine-adapter/zenbpm-test-container` | `process-engine-adapter-zenbpm-test-container` | the engine container for tests; knows no other module of the adapter, so that client and core can test against it (D3) | Testcontainers |
| `engine-adapter/adapter-testing` | not published | shared fixtures for the adapter's own tests | test libraries |
| `bom` | `process-engine-adapter-zenbpm-bom` | versions of the published artifacts | |
| `examples/java-common-fixture`, `examples/java-zenbpm` | not published | the example application of the Camunda 8 adapter, on ZenBPM | starter |

The client is a module of its own because it knows the engine and nothing of the Process Engine API, and a later
Quarkus extension uses it as it is. It stays in this repository: there is no client library shared with the
VanillaBP adapter (answer to question 14).

Packages: `org.pbinitiative.zenbpm.processengineapi.adapter` with sub-packages `client`, `command`, `process`, `correlation`,
`deploy`, `decision`, `task`, `springboot`, `testing` (D2), and `testcontainer` for the engine container, so that no package
is spread over two jars.

## 3. Classes

### zenbpm-client

| Class | Responsibility |
|---|---|
| `ZenBpmRestClient` | one method per endpoint of [analysis 01, section 2](../analysis/01-zenbpm-capabilities.md); returns DTOs; throws `ZenBpmException` |
| `ZenBpmJobStream` | opens the stream with a client id, sends subscriptions and replaces them, hands pushed jobs to a listener, reconnects, re-subscribes; `JobStreamState` says how it is doing |
| `ZenBpmException`, `ZenBpmErrors` | status, method and path become `Gone`, `NotWaiting`, `LockLost`, `Permanent`, `Unavailable` or `OutcomeUnknown` (D7) |
| `ZenBpmCommandRetry` | repeats a call that ended `Unavailable`, within a time limit and before the job's lock lapses (D7); repeats a read until it finds what was written (G23) |
| `VariablesConverter` | variables to JSON and back; `JacksonVariablesConverter` is the default (decision 44 in [DECISIONS.md](../../DECISIONS.md)) |
| `ZenBpmEngineWait` | waits for readiness, reads the engine's commit, warns when it is not the tested one (D6, decision 48 in [DECISIONS.md](../../DECISIONS.md)) |
| `ZenBpmClientConfiguration` | addresses, timeouts, client id, TLS switches |
| DTOs under `client.api` | `JobRef`, `WaitingJobRef`, `ProcessInstanceRef`, `ProcessDefinitionRef`, `Page`, `JobFailure`, `DecisionResult` with `EvaluatedDecision`, and `DecisionOutput`, which keeps the JSON until a type is asked for |

### zenbpm-core

| Class | Implements | Engine calls |
|---|---|---|
| `EngineCommands` | | none of its own; runs the commands of every API in their execution mode, hands them the client with its repetition, and turns a failure into a failed future (D39, D41) |
| `StartProcessApiImpl` | `StartProcessApi` | `POST /process-instances`; at an element `GET /process-definitions` and `POST /modify/start-process-instance` (D23); by message `POST /messages` (D38) |
| `CorrelationApiImpl` | `CorrelationApi` | `POST /messages` |
| `SignalApiImpl` | `SignalApi` | none; refuses (D26) |
| `DeploymentApiImpl` | `DeploymentApi` | `POST /process-definitions`, `POST /dmn-resource-definitions` |
| `EvaluateDecisionApiImpl` | `EvaluateDecisionApi` | `POST /decision-definitions/{id}/evaluate` |
| `ZenBpmTaskSubscriptionApiImpl` | `TaskSubscriptionApi`, extends `AbstractTaskSubscriptionApiImpl` | tells its `TaskSubscriptionListener`s, the deliveries, about new and removed subscriptions |
| `SubscribingServiceTaskDelivery` | `TaskSubscriptionListener` | receives the jobs, matches them, calls the handlers; `POST /jobs/{key}/fail` for a job nobody accepts and a handler that throws |
| `JobTypeSubscriptions`, `HeldSlots` | | the subscriptions of the stream, one per job type, and the slots its cap is raised by (D8, D42) |
| `PullUserTaskDelivery` | `RefreshableDelivery` | `GET /jobs`, `GET /jobs/{key}`, `GET /process-instances/{key}` |
| `OpenUserTasks`, `OpenUserTask` | | none; the user tasks known here by task id, and the state of each: subscription, assignee told, what is owed, how it ended (D17) |
| `JobEnricher` | | `GET /process-instances/{key}`, `GET /jobs/{key}`; cache (D11, D12) |
| `JobLockKeeper` | | `POST /jobs/{key}/extend-lock`, `GET /jobs/{key}` (D9) |
| `OpenDeliveries`, `OpenDelivery` | | none; the open deliveries by task id, and the state of each: token, lock, commands under way. It ends once (D40) |
| `WorkUnderWay` | | none; counts the calls that still need the locks, so that the stop can wait for them (D30) |
| `ConcurrentSubscriptionRepository` | `SubscriptionRepository` | none; safe while subscriptions come and go (D8) |
| `ZenBpmServiceTaskCompletionApiImpl` | `ServiceTaskCompletionApi` | `POST /jobs/{key}/complete`, `POST /jobs/{key}/fail` |
| `ZenBpmUserTaskCompletionApiImpl` | `UserTaskCompletionApi` | the same two calls, and `GET /jobs/{key}` |
| `ZenBpmUserTaskModificationApiImpl` | `UserTaskModificationApi` | `GET /jobs/{key}`, `POST /jobs/{key}/assign`, `PATCH` and `DELETE` of instance variables |
| `TaskInformationExtensions` | | maps a job to `TaskInformation` ([analysis 02, section 8](../analysis/02-api-requirements-mapping.md)) |

### zenbpm-spring-boot-starter

| Class | Responsibility |
|---|---|
| `ZenBpmAdapterProperties` | the configuration of section 7; refuses what cannot work |
| `ConditionalOnZenBpmAdapterEnabled`, `ConditionalOnServiceTaskDeliveryStrategy`, `ConditionalOnUserTaskDeliveryStrategy` | conditions for the beans of the adapter, and for those an application brings with the strategy `CUSTOM` |
| `ZenBpmPropertyException`, `ZenBpmPropertyFailureAnalyzer` | what Spring Boot prints about a property that cannot be used |
| `ZenBpmClientAutoConfiguration` | `ZenBpmRestClient` and, with `SUBSCRIPTION`, `ZenBpmJobStream` from the properties |
| `ZenBpmVariablesConfigurations`, `Jackson3VariablesConverter` | which mapper of the application the variables go through (D31) |
| `ZenBpmAdapterAutoConfiguration` | the API beans, named `zenbpm-start-process-api` and so on; `ConcurrentSubscriptionRepository` if no repository is present; what the deliveries and the APIs share; the application's `TaskExecutionObserver` beans, passed to the subscription API and wrapped around both completion APIs (decision 47 in [DECISIONS.md](../../DECISIONS.md)) |
| `ZenBpmEngineConnection` | owns the executor of the commands, and ends it before the client |
| `ZenBpmDeliveryLifecycle` | starts the deliveries at `RUNNING` and stops them at `STOPPING`, once each; keeps the application alive in between (D30) |
| `ScheduledUserTaskDelivery` | the clock of `PullUserTaskDelivery`: one thread, the first look at once |
| `ZenBpmStartupCheck`, `ZenBpmNotReadyFailureAnalyzer` | holds the start until the engine is ready, or fails it and says what to look at (decision 48) |
| `ZenBpmHealthAutoConfiguration`, `ZenBpmHealthIndicator` | with Spring Boot's health on the class path: up when the engine says it is ready; the state of the stream and the phase of the lifecycle are details (decision 48) |

### zenbpm-testing

| Class | Responsibility |
|---|---|
| `ZenBpmProcessTestInitializer` | registered through `ServiceLoader`; qualifier `zenbpm` |
| `ZenBpmProcessTestContext` | the adapter as one test uses it: client, APIs and both deliveries; remembers the instances it started and cancels them on close (decision 33 in [DECISIONS.md](../../DECISIONS.md)) |
| `ZenBpmProcessTestSettings` | the settings of the annotation, checked |
| `TestEngineCalls` | the two calls only a test makes: cancelling an instance, and `POST /system/v1/timers/advance` for `timePasses` (decision 33) |
| `ZenBpmEngineContainer` | in `zenbpm-test-container`: the pinned image in Testcontainers, in the engine's test mode (ported from `EngineUnderTest`); built |
| `TcpRelay` | in `zenbpm-test-container`: cuts and restores the connection to an engine (ported); built |
| `ZenBpmQueryApi`, `ZenBpmAssertApi`, `ZenBpmPayloadApi` | the testing interfaces over REST reads (decision 49) |
| `InstanceReader`, `TaskFinder` | read an instance with its sub-processes, and find the tasks a test asks for |
| `ZenBpmRuntimeApis`, `EngineAtRest` | the APIs of the adapter; what moves an instance waits until the engine has done what follows (decision 49) |
| `Eventually`, `Standing` | repeat an assertion until its time is over, and say where the instance stands then |
| `TaskSnapshots` | in `zenbpm-core`: a task found in a list, with the meta and the payload its handler would get |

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
  J->>D: receive(job)
  D->>K: keep(delivery)
  Note over K,E: at half the lock time a read of the job and extend-lock, until the task ends
  Note over D: the rest on a thread of the handler pool
  D->>N: owningInstance(job)
  N->>E: GET /process-instances/{key} (cached)
  D->>D: find subscription whose restrictions match
  alt a subscription matches
    D->>H: accept(TaskInformation, payload)
    H->>C: completeTask(CompleteTaskCmd)
    C->>E: POST /jobs/{key}/complete (payload)
    C->>H: termination(reason = complete)
    C-->>H: the future is completed
  else none matches
    D->>E: POST /jobs/{key}/fail (retries unchanged, growing pause, client id, token)
  end
```

The handler may return before the task is completed; the application may complete it minutes later from another
thread. That is why the lock is kept by the adapter and not by the handler call (D9).

If the handler throws, the adapter fails the job with one retry less, as the Camunda 8 adapter does, and calls
the termination handler with reason `delete`. After the stop has begun it does not (D30). When the handler sent a command for the task
before it threw, that command decides (D40).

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
    alt it ended here, and the list may be old
      Note over P: nothing, or a read of the job when it may be active again
    else its subscription has not received it
      P->>E: GET /process-instances/{key}
      P->>H: accept(reason = create)
    else delivered, assignee changed
      P->>E: GET /process-instances/{key}
      P->>H: accept(reason = assign)
    else delivered, payload changed through this adapter
      P->>E: GET /process-instances/{key}
      P->>H: accept(reason = update)
    else delivered, unchanged
      Note over P: nothing
    end
  end
  loop each delivered task not seen in this look
    P->>E: GET /jobs/{key}
    alt still active
      Note over P: nothing, the page skipped it
    else completed
      P->>H: termination(reason = complete)
    else terminated, failed, or gone at two looks
      P->>H: termination(reason = delete)
    end
  end
```

The poller compares each look with the tasks it delivered. It does not need the `terminated` list: the read of a
missing task tells what became of it. A task completed through this adapter has already ended in `OpenUserTasks`, which
the completion API shares. Its key is kept there until two complete looks no longer list it, so that an old list does
not bring it back.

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
  else 201, no outcome
    C-->>A: failed future: OutcomeUnknown
  else 201, outcome started
    C->>C: warn: nothing waited, a new instance was started (G7)
    C-->>A: Empty
  else 404, retry window open
    C->>E: POST /messages, again after a pause
  else 404, window closed
    C-->>A: failed future: NotWaiting, which may have had an effect (G25)
  else 500
    C-->>A: failed future: Permanent, which may have had an effect (G25)
  end
```

`correlated` does not prove that the instance with this key took the message: one that waits for the name without a key takes it when nothing matches, and the
answer is the same (G7). Nor does it prove that the instance has the payload and went on (D25). The window also ends when the application gives up its future.

### 4.5 Startup and shutdown

| Lifecycle phase | What the adapter does |
|---|---|
| right before `INFRASTRUCTURE_READY` | waits up to `engine.startup-wait` for the engine to be ready, and fails the start when it is not; logs the engine's version and commit. The client is there before, with the beans. An application may deploy at `INFRASTRUCTURE_READY` (decision 48 in [DECISIONS.md](../../DECISIONS.md)). |
| `SUBSCRIPTION_REGISTRATION` | the application registers its subscriptions; nothing is delivered yet |
| `RUNNING` | opens the stream and subscribes each job type; looks for user tasks at once, and again and again |
| `STOPPING` | cancels the looks; unsubscribes every type; waits up to `service-tasks.shutdown-grace`, all together, for running handlers and commands under way, whose locks are still extended, and for the look that runs; then stops the lock keeper and closes the stream. The engine drops the locks at once and hands the open jobs to another client (D30). |
| after it, when the beans end | waits five seconds for the commands of a web server that was still serving, and closes the client (decision 47 in [DECISIONS.md](../../DECISIONS.md)) |

A subscription added after `RUNNING` is sent on the open stream at once.

## 5. Threads

| Thread or pool | Work | Size |
|---|---|---|
| gRPC executor | receives pushed jobs, registers them with the lock keeper, puts them into the queue of the handler pool | gRPC default |
| handler pool | enrichment, matching, the handler call | `service-tasks.handler-threads` |
| command executor | commands and reads for the API, and what the application adds to their futures; never a handler | one virtual thread per command (D39) |
| timer of the delivery | begins the rounds of the lock keeper and collects the changes of the caps; it never waits itself | 1 |
| lock keeper | a read of the job and an extension | one virtual thread per job and round |
| failures, hand-backs and terminations of the delivery | the calls that need no handler thread, and the termination handler where the stream or the keeper ended a task | one virtual thread each |
| user-task scheduler | one look at a time, with the handlers of user tasks (D17); the time between two looks counts from the end of the first | 1 |
| keep-alive | nothing. It is the one thread that is no daemon, and lives from `RUNNING` to `STOPPING` while the adapter delivers something (D30) | 1 |

The delivery owns the handler pool and the timer, and ends both. The handler pool, the command executor and the lock keeper are separate because a handler may wait for its own completion (D39).

Every module runs on Java 21 (decision 45 in [DECISIONS.md](../../DECISIONS.md)), so virtual threads are available everywhere. The command
executor uses them, because its threads only wait: for the engine, or for the next attempt.

## 6. Failure handling

| Situation | Classification | Adapter behaviour |
|---|---|---|
| `502`, `503`, `504`, timeout, interrupt or broken connection, on a call that is safe to repeat (D7) | unavailable | repeat within `engine.command-retry-time` and before the job's lock lapses, then fail the future |
| the same on a start, a publication, or a failure without its delivery token, as for a task this instance does not hold | outcome unknown | fail the future at once; never repeat |
| the connection could not be opened | unavailable | repeat, whatever the call: nothing was sent |
| an answer `2xx` that broke off | none, where only the status counts (completing, failing, assigning, variables); otherwise as a broken connection | |
| an answer `2xx` that is complete and not what `api.yaml` promises | permanent; for a start or a publication outcome unknown, since it happened | fail the future at once |
| `500` | permanent | fail the future at once; for a start the text says that an instance may exist (G25) |
| `400`, `413`, `415`; `404` or `409` on a start | permanent | fail the future at once; for a `404` or `409` at an element, a `409` by definition and a `404` by message the text says that an instance may exist (G25) |
| `404` on a read | none: `null` | |
| `404` or `409` on setting variables, deploying or evaluating; `409` on deleting a variable | permanent | fail the future at once. A `404` on setting variables can come from a node that lags behind (G23): for an instance started a moment ago the caller asks again. |
| every other status, a proxy's `401`, `403`, `429` or redirect among them | permanent | fail the future at once |
| `500` on completing or failing a job | permanent, but the job may have ended (G25) | read the job. Ended: the task ends, and the text of the exception says so. A failure is sent once more then: only when the engine accepts it did it end the job (D14). Otherwise the task stays open. The future fails in every case. |
| `404` on a job; `409` on completing | the job is gone | call the termination handler with `delete`, fail the future. Completing a job that is already completed is answered `201`, not `409`. |
| `409` on failing a job | the job is gone, or the delivery was superseded | read the job. Ended: as above. Still active: another delivery is the current one, and nothing ends. A failure that a repeat overtook is sent again with the token of the repeat (D40). |
| `409` on extend-lock | the lock of this delivery is lost | stop extending, and wait for the job to come again while the stream is away and five seconds longer. Then terminate that delivery with `delete`. A later completion is still sent, since the engine accepts it (D40). |
| no answer to extend-lock | | again after 50 ms, then after growing pauses, also after the end of the lock (D9) |
| the lock keeper finds the job no longer active | the job is gone | stop extending; terminate with `complete` when it was completed, with `delete` otherwise (D9) |
| `404` on a message | nothing waits, or a step after it failed | fail the future; the text says that the message may have had an effect. A correlation may repeat it within `correlation.retry-window` (D25). |
| `500` on a message | permanent, but a step after the message may have failed (G25); an instance with an incident takes none (G36) | fail the future at once, with the same text (D25) |
| `404` on deleting a variable | none: `false`, already gone, or not yet seen by the node asked (G23) | success (D20) |
| `201` on a message without an outcome | outcome unknown | fail the future at once (D25, D38) |
| stream broken | | reconnect after 1 s, doubling to 30 s, with jitter; re-send every subscription. The engine drops the locks at once and hands the open jobs out again, to this application instance or another. |
| a job is pushed again while its delivery is open | | same `attempt`: adopt the new token, do not call the handler. Otherwise: terminate the first delivery with `delete`, or as the answer to a command says that is under way for it, and then deliver the second (D40). |

A handler must expect to see a task more than once (G15).

## 7. Configuration

Prefix `dev.bpm-crafters.process-api.adapter.zenbpm` (D30; settled by the answer to question 12).

| Property | Default | Meaning |
|---|---|---|
| `enabled` | `false` | turns the adapter on; without it there is no bean of the adapter |
| `engine.rest-address` | `http://localhost:8080` | base address of the REST API, without `/v1` |
| `engine.grpc-address` | `localhost:9090` | address of the stream |
| `engine.grpc-plaintext` | `true` | `false` for TLS at a proxy |
| `engine.client-id` | host name plus a random suffix | identifies this application instance on the stream; must be unique. A random one is made at every start. |
| `engine.request-timeout` | `PT10S` | per REST call, the question of the health indicator included |
| `engine.command-retry-time` | `PT30S` | how long a call that is safe to repeat is repeated (D7) |
| `engine.startup-wait` | `PT1M` | how long the start waits for the engine to be ready. Then it fails. The last question may take `engine.request-timeout` more. `PT0S` asks once (decision 48 in [DECISIONS.md](../../DECISIONS.md)). |
| `engine.headers.*` | none | fixed headers on every call, for a proxy that authenticates. Their values are taken out of every text the client quotes. |
| `service-tasks.delivery-strategy` | required | `SUBSCRIPTION` or `CUSTOM` |
| `service-tasks.max-active-jobs` | `32` | per job type: how many jobs may run or wait for a thread. Tasks that are open after their handler returned come on top (D42). |
| `service-tasks.handler-threads` | `32` | how many handlers run at once, over all job types (D39) |
| `service-tasks.lock-time-in-seconds` | `300` | sent as `lock_duration_ms`; overridden by `workerLockDurationInMilliseconds`, the longest among the subscriptions of a type (D8) |
| `service-tasks.max-lock-time` | `PT1H` | how long the adapter keeps extending a lock for an open task |
| `service-tasks.retry-timeout-in-seconds` | none | backoff of a failure whose command names none; without it the model's `retryBackoff` decides (D15) |
| `service-tasks.unmatched-max-backoff` | `PT1M` | the longest pause of a job that matches no subscription (D10) |
| `service-tasks.shutdown-grace` | `PT20S` | how long `STOPPING` waits for running handlers of both kinds and for commands about service tasks that are under way. The end can take seven seconds more, and a web server ends only after that (D30). |
| `user-tasks.delivery-strategy` | required | `SCHEDULED` polls; `CUSTOM` creates no delivery and leaves it to the application; `DISABLED` does not poll and refuses subscriptions for user tasks (D17) |
| `user-tasks.schedule-delivery-fixed-rate-in-seconds` | `5` | time between two looks, from the end of one to the beginning of the next |
| `user-tasks.job-types` | `user-task-type` | the job types that are user tasks |
| `correlation.retry-window` | `PT0S` | how long a `404` on a correlation is repeated. A `404` can follow a message that was taken (G25); a repeat then sends a second one, which can start an instance, or leave one more failed instance each time (D25). |

Names follow `C8AdapterProperties` where a counterpart exists, and so do defaults, except
`service-tasks.retry-timeout-in-seconds` (5 there).

A value that is missing or cannot work stops the start and is reported with the full name of its property (decision 30 in [DECISIONS.md](../../DECISIONS.md)). A duration is written as `20s` or
`PT20S`; Spring Boot takes a bare number for milliseconds.

Each property can be set as an environment variable by Spring Boot's rule: dots become underscores, dashes are
dropped, upper case. `user-tasks.delivery-strategy` is
`DEV_BPMCRAFTERS_PROCESSAPI_ADAPTER_ZENBPM_USERTASKS_DELIVERYSTRATEGY`. The name of a header loses its case and its dashes on that way, so `X-Api-Key` arrives as `xapikey`: write the names
into a file, and their values as `${API_KEY}`.

## 8. Tests

| Level | Where | Against |
|---|---|---|
| Unit | `zenbpm-client`, `zenbpm-core` | mocked client; a local gRPC server for the stream's reconnect logic |
| Engine integration | `zenbpm-client`, `zenbpm-core`, starter | the pinned engine in Testcontainers |
| Contract | `zenbpm-testing` | the six suites, with models under `contract/zenbpm/`; one scenario is skipped (G1), and CI fails for any other |
| Example | `examples/java-zenbpm` | the example's scenario tests on the pinned engine, and the application itself with an engine of its own |

The engine container starts once per test JVM. Tests use unique process ids and business keys instead of a clean
engine; a contract scenario cleans up after itself (D33). A test that moves timers runs on its own, because the
call moves the timers of the whole engine; those of `zenbpm-testing` use the shared engine, since their JVM runs one test at a time. A nightly job runs the engine integration and contract tests against the `dev` image and may fail without failing the build;
it starts once the engine's `main`, which that image follows, contains the pinned changes.
