# 01. What ZenBPM offers a client

Read from the engine at v1.11.0, commit `b04e7d0f`, and revised on 2026-12-28 and 2026-12-29 for the changes up to the
pinned commit `a1c174fe`. Each statement names its source.

## 1. Transports

| Transport | Default address | What it carries | Source |
|---|---|---|---|
| REST | `:8080`, under `/v1` | everything except job push | `zenbpm/openapi/api.yaml` |
| REST, system | `:8080`, under `/system` | status, health, metrics, backup | `zenbpm/openapi/system.yaml` |
| gRPC | `:9090` | one call, `JobStream` | `zenbpm/pkg/zenclient/proto/zenbpm.proto` |

There is no gRPC call to deploy, to start, or to publish a message. A client needs both transports.

Neither transport checks who calls. The REST middleware is request id, logging, recovery, CORS, tracing and
request validation (`zenbpm/internal/rest/server.go`). The gRPC server has recovery and tracing interceptors and no
credentials (`zenbpm/internal/grpc/server.go`).

Any node takes any request and passes it to the leader of the partition the key belongs to. Keys are 64-bit
numbers that carry their partition (`zenbpm/pkg/zenflake/snowflake.go`). A leader change shows as `503`.

## 2. REST endpoints the adapter needs

| Call | Purpose | Adapter use |
|---|---|---|
| `POST /process-definitions` | deploy one BPMN file, sent as `application/octet-stream` | `DeploymentApi` |
| `GET /process-definitions?bpmnProcessId=&onlyLatest=` | find the latest version of a process | start at element |
| `GET /process-definitions/{key}` | one definition with its XML | tests |
| `POST /dmn-resource-definitions` | deploy one DMN file | `DeploymentApi` |
| `POST /decision-definitions/{decisionId}/evaluate` | evaluate a decision | `EvaluateDecisionApi` |
| `POST /process-instances` | start by `bpmnProcessId` or by definition key | `StartProcessApi` |
| `POST /modify/start-process-instance` | start at chosen elements, by definition key | `StartProcessApi` |
| `GET /process-instances` | list, filtered by `bpmnProcessId`, `businessKey`, `createdFrom`, `state`, `activityId` | tests |
| `GET /process-instances/{key}` | one instance with its active elements | job enrichment; tests |
| `PATCH /process-instances/{key}/variables` | set variables | task payload |
| `DELETE /process-instances/{key}/variables/{name}` | delete a variable | task payload |
| `GET /process-instances/{key}/history` | the elements an instance passed | tests |
| `GET /process-instances/{key}/incidents` | incidents of an instance | tests |
| `GET /jobs?jobType=&state=&assignee=&processInstanceKey=` | list jobs, paged, 100 at most per page | user-task poller; tests |
| `GET /jobs/{key}` | one job | enrichment; checks before completion |
| `POST /jobs/{key}/complete` | complete a job; repeating it is harmless | both completion APIs |
| `POST /jobs/{key}/fail` | fail a job, or throw a BPMN error when an error code is given | both completion APIs |
| `POST /jobs/{key}/extend-lock` | extend the lock a stream holds | lock keeper |
| `POST /jobs/{key}/assign` | set the assignee; `null` or an empty string clears it | `UserTaskModificationApi` |
| `POST /messages` | publish a message | `CorrelationApi`, start by message |
| `GET /system/status` | version and commit (12 characters) of the engine | startup check |
| `POST /system/v1/timers/advance` | make waiting timers due earlier; refused with `403` unless the engine runs in test mode | testing module only |
| `GET /system/health/ready` | readiness | waiting for the engine in tests |

All of them: `zenbpm/openapi/api.yaml`, the last two `zenbpm/openapi/system.yaml`.

The testing module also uses `POST /process-instances/{key}/cancel`. The adapter does not need: archive and delete
of definitions, `POST /modify/process-instance`,
statistics, child processes, event subscriptions, `POST /jobs/{key}/retries`, `POST /incidents/{key}/resolve`,
decision instances.

## 3. The job stream

One bidirectional call, `JobStream` (`zenbpm/pkg/zenclient/proto/zenbpm.proto`), described in
`zenbpm/docs/reference/jobs.md`.

| Step | How |
|---|---|
| Identify | gRPC metadata `client_id` (`zenbpm/internal/cluster/jobmanager/server.go`). Without it the server makes one up (`zenbpm/internal/grpc/server.go`). A second client with the same id is refused (`addClient` in `zenbpm/internal/cluster/jobmanager/client.go`). |
| Subscribe | `StreamSubscriptionRequest` with `job_type`, `TYPE_SUBSCRIBE`, `lock_duration_ms`, `max_active_jobs`. One request per job type. There is no subscription to all types. |
| Unsubscribe | the same request with `TYPE_UNSUBSCRIBE` |
| Receive | the server pushes `WaitingJob` messages, in turn across the clients of a type, the oldest job first. A pushed job is locked to its client until `lock_until`. |
| Complete | `JobCompleteRequest` on the stream, or `POST /jobs/{key}/complete` |
| Fail | `JobFailRequest` on the stream, or `POST /jobs/{key}/fail`. An `error_code` makes it a BPMN error. `retries`, `retry_backoff_ms` and `delivery_token` are optional. Over REST the lock is released, and the backoff kept, only when the request names the stream's `clientId` or the `deliveryToken` (tried). |
| Extend lock | `JobExtendLockRequest` on the stream, or `POST /jobs/{key}/extend-lock` with the `clientId`. Without a `deliveryToken` it extends whichever delivery the client holds. |

Limits and defaults (`zenbpm/docs/reference/jobs.md`): the lock is 30 seconds by default and 24 hours at most;
`max_active_jobs` is 10 by default and 1000 at most, counted per client, job type and partition leader.

What a `WaitingJob` carries: `key`, `instance_key`, `type`, `element_id`, `element_type`, `input_variables`,
`headers`, `created_at`, `lock_until`, `retries`, `attempt`, `delivery_token`, `listener_event_type`.

What it does not carry: the process definition key, the `bpmnProcessId`, the element instance key, the instance
that owns a sub-process. The REST `Job` adds `elementInstanceKey`, `state`, `assignee` and the retry fields, and
still lacks the definition data.

Five properties of the lock matter to a client:

- Locks are kept in the memory of the partition leader. After a leader change every locked job is pushed again
  (`zenbpm/docs/reference/jobs.md`).
- The locks of a client are dropped the moment its stream ends, and the jobs are handed out again at once
  (`removeClient` in `zenbpm/internal/cluster/jobmanager/server.go`; tried).
- A locked job counts against `max_active_jobs` of its client and type until it is completed or failed or the lock
  lapses (`zenbpm/internal/cluster/jobmanager/server.go`).
- The lock of a terminated job stays until it lapses, and it can still be extended (tried).
- The stream never pushes a job that was terminated. A client learns of a termination only by asking.

## 4. Jobs, retries and errors

- The job type comes from the `taskDefinition` extension element. Extension elements are matched by local name,
  so `zeebe:taskDefinition` and `zenbpm:taskDefinition` both work (`zenbpm/docs/reference/bpmn/bpmn-engine.md`).
- Retries come from the model, else from `jobs.defaultRetries`, which is 1 (`zenbpm/internal/config/config.go`).
  With one attempt, the first failure without an error code is an incident.
- A fail request may set the remaining retries and a backoff in whole seconds. Without a count the engine takes one
  retry off. Without a backoff the model's
  `retryBackoff` decides, else `jobs.defaultRetryBackoff`. Every failure without an error code raises `attempts` and
  is kept in the job's failure history, also one that leaves the retries unchanged. A `delivery_token` makes a repeated failure
  harmless (`zenbpm/docs/reference/jobs.md`).
- A fail request with an error code is caught by an error boundary event or an error event sub-process. If
  nothing catches it, the engine raises an incident. The caught job ends in state `terminated`.
- Job states: `active`, `completed`, `terminated`, `failed` (`zenbpm/openapi/api.yaml`, `JobState`).

## 5. User tasks

A user task is a job. `createUserTask` hands over to the code that creates any job (`zenbpm/pkg/bpmn/usertasks.go`).

| Aspect | What the engine does | Source |
|---|---|---|
| Job type | the task's `taskDefinition`, else the engine-wide default `user-task-type` | `zenbpm/pkg/bpmn/model/bpmn20/activities.go` |
| Recognising one | `elementType` is `USER_TASK`, and `listenerEventType` is empty | `zenbpm/docs/reference/jobs.md` |
| Assignee | read from `assignmentDefinition`, evaluated, kept on the job; changed with `POST /jobs/{key}/assign` | `zenbpm/pkg/bpmn/model/extensions/assignment_definition.go`, `zenbpm/pkg/bpmn/jobs.go` |
| Candidate groups | read from the model, used only by handlers that run inside the engine process; not stored on the job and not in the API | `zenbpm/pkg/bpmn/task_handler.go` |
| Candidate users, due date, follow-up date, priority, form key | not read | no match in `zenbpm/pkg` or `zenbpm/internal` |
| Form | by convention a form-js schema in the input variable `ZEN_FORM` | `zenbpm/docs/getting-started/orchestrate-human-tasks.mdx` |
| Events | none. No call tells a client that a user task was created, changed or cancelled. | `zenbpm/openapi/api.yaml`, `zenbpm/pkg/zenclient/proto/zenbpm.proto` |

Execution listeners (`zenbpm/docs/reference/bpmn/execution-listeners.md`) run on user tasks at `start` and `end`.
A `start` listener runs before the job of the task exists, and no listener runs when the task is left by a
boundary event or a cancellation. They cannot report the life of a user task.

## 6. Messages

`POST /messages` takes `messageName`, an optional `correlationKey`, and `variables`. It answers `201` with the
`processInstanceKey` of the instance it started or reached and an `outcome`, `started` or `correlated`
(`PublishMessageResult` in `zenbpm/openapi/api.yaml`). Both are absent when a message for an event sub-process did
not reach its instance. A message caught inside a sub-process names the sub-process's own row.

What happens (`zenbpm/internal/cluster/node.go`, `PublishMessage` and the functions it calls):

1. Without a correlation key: the message goes to the subscription for the name alone. That is usually a message
   start event; it can also be an instance that waits for a message without a correlation key. If there is none,
   `404`.
2. With a correlation key: the message goes to the instance that waits for that name and key.
3. With a correlation key that nothing waits for: the engine logs a warning and falls back to step 1, ignoring
   the key. If there is no start event either, `404`.

A message start event starts an instance for every message, also for messages that arrive together. A receive task
that starts instances has one active instance at a time; until it ends, further messages are answered `404`.

One subscription is active for a message name and correlation key at a time. A second instance that waits for the
same pair ends in state `failed` (tried).

There is no buffering, no time to live, no message id and no duplicate detection. A message published before its
subscription exists is lost, and the caller gets `404`.

One publication has one consumer. Supported catching elements: message start event, intermediate catch event,
boundary event, receive task, and the start of an event sub-process
(`zenbpm/docs/reference/bpmn/supported-elements/events/message-events.md`). The correlation key of a catching
element comes from `zenbpm:subscription correlationKey` on the `bpmn:message`.

## 7. Variables

- Variables are JSON. Numbers are held as 64-bit floats, so an integer above 2^53 comes back rounded.
- Input and output mappings use FEEL. An expression is evaluated only when it starts with `=`
  (`zenbpm/docs/reference/bpmn/variable-mapping.md`).
- **A task propagates only its mapped outputs.** `PropagateOnlyMappedOutputs` returns nothing when the element
  has no output mappings (`zenbpm/pkg/bpmn/runtime/varholder.go`); job completion uses it
  (`zenbpm/pkg/bpmn/jobs_api.go`). Variables sent with a completion are dropped unless the model maps them.
- Sub-processes follow the same rule when they end (`zenbpm/pkg/bpmn/sub_process.go`).
- Catching events are different: without mappings they propagate everything (`PropagateMappedOutputsOrAll`).
- The one job that writes to the instance without a mapping is that of an `end` execution listener
  (`zenbpm/docs/reference/bpmn/execution-listeners.md`).
- A sub-process, a multi-instance body and a called process are each a process instance row of their own, with
  their own variables and a `parentProcessInstanceKey`. The row's `processType` is `subprocess`, `multiInstance`
  or `callActivity`; a started instance is `default` (`zenbpm/openapi/api.yaml`, `ProcessInstanceProcessType`).
- A new scope starts with a copy of its parent's variables (`NewVariableHolder` in
  `zenbpm/pkg/bpmn/runtime/varholder.go`). An iteration of a multi-instance element does not: its job holds the item
  and the mapped inputs only (`zenbpm/pkg/bpmn/multi_instance.go`; tried).
- There are no variables local to a task beyond the job's input variables.

## 8. Deployment and start

- A deployment is one BPMN file with one process. It answers with the `processDefinitionKey`: `201` for a new
  version, `200` when the content equals the latest version, `409` when it would bring back an archived version.
- There is no deployment entity, no deployment time and no way to deploy several resources in one request.
- A start takes `bpmnProcessId` (latest version) or `processDefinitionKey`, `variables`, and an optional
  `businessKey`. It runs until the instance waits or ends and answers with the instance: `key`, `state`,
  `variables`, `activeElementInstances`.
- A start at chosen elements takes the definition key only, and no business key.
- A start by definition whose first step fails is answered `201` with an instance in state `failed`. A start at an
  element or by message in the same case is answered `404` or `500`, although the instance is stored (tried).

## 9. BPMN coverage

From `zenbpm/docs/reference/bpmn/supported-elements/index.mdx` and `zenbpm/pkg/bpmn/unsupported_elements_test.go`.

| Supported | Not supported |
|---|---|
| none, message and timer start events | signal catch, throw and boundary events (a signal start or end event deploys and runs as a plain one, tried) |
| message, timer and link intermediate events | escalation, conditional, compensation and cancel events |
| message, timer and error boundary events | script task, plain `bpmn:task` (deployment fails) |
| service, user, send, receive, manual and business rule tasks | complex gateway, loop marker, ad-hoc sub-process |
| call activity, sub-process, event sub-process | transaction |
| parallel and sequential multi-instance | completion condition of a multi-instance |
| exclusive, inclusive, parallel and event-based gateways | conditional sequence flow out of an activity |

## 10. Running the engine for tests

- Image `ghcr.io/pbinitiative/zenbpm`; tag `dev` follows the main branch.
- One node starts with `CLUSTER_RAFT_BOOTSTRAP_EXPECT=1`. `GET /system/health/ready` tells when it is ready.
- There is no in-memory mode for the JVM and no way to move the engine's clock. Timers fire on real time;
  `POLL_TIMER_DELAY_SECONDS` sets how often the engine looks for due timers (`zenbpm/pkg/bpmn/engine.go`).
- With `CLUSTER_ENGINE_TEST_MODE=true`, `POST /system/v1/timers/advance` moves the due dates of the waiting timers
  earlier and returns after the due ones have fired and the work that follows is done
  (`zenbpm/openapi/system.yaml`). It takes an ISO 8601 duration in whole seconds or larger units, without years
  and months, and an optional `processInstanceKey`.
- Reads are answered by a follower and may lag behind a write by a moment (VanillaBP adapter GAPS 20).
