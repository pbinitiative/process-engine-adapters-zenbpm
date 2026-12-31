# 03. Deviations and gaps (draft)

This is the draft of [GAPS.md](../../GAPS.md), followed by the draft of the user-facing deviations section.

A gap is something the Process Engine API promises, or the Camunda 8 adapter offers, that ZenBPM does not carry as
it is at the pinned commit `a1c174fe`. Each row names the evidence in the engine source, read at `b04e7d0f`
(v1.11.0) unless it says otherwise, what the adapter does instead, and the engine change that would close the gap. Every adapter behaviour below is *planned*.
A row this adapter has measured is in [GAPS.md](../../GAPS.md) as well, and what stands there counts. Rows 5, 8 and 27 are closed at the pin and stay for their numbers. Rows 15, 16, 21 and 23 rest on measurements of the VanillaBP adapter and
are measured again in the story named.

D*n* points to [02-design-decisions.md](02-design-decisions.md), E12.*n* to
[../plan/epic-12-engine-enablement.md](../plan/epic-12-engine-enablement.md).

## 1. Gaps

| # | Gap | Evidence | Adapter behaviour (planned) | Engine change which would close it |
|---|---|---|---|---|
| 1 | No signals: a catch, throw or boundary event with a signal does not deploy, and no call sends one. A start or end event with a signal deploys and runs as a plain one, without a warning (tried) | `zenbpm/docs/reference/bpmn/supported-elements/index.mdx`; `zenbpm/pkg/bpmn/model/bpmn20/events.go`; no signal path in `zenbpm/openapi/api.yaml` | `sendSignal` fails with `UnsupportedOperationException` (D26); the signal scenario of the contract suite is skipped | signal events and a broadcast call (E12.6); not planned, see the answer to question 7 |
| 2 | No tenants | no tenant field in `zenbpm/openapi/api.yaml` or `zenbpm/pkg/zenclient/proto/zenbpm.proto` | `tenantId` is accepted and silently ignored on every command and subscription; nothing separates tenants (D27) | tenants (E12.9) |
| 3 | No authentication and no TLS | `zenbpm/internal/rest/server.go` (middleware); `zenbpm/internal/grpc/server.go` (interceptors) | none; the adapter can be pointed at a proxy (D34) | authentication and TLS (E12.10) |
| 4 | Variables sent with a completion reach the process only through output mappings; a sub-process hands its variables to its parent the same way | `PropagateOnlyMappedOutputs` in `zenbpm/pkg/bpmn/runtime/varholder.go`, called from `zenbpm/pkg/bpmn/jobs_api.go` and `zenbpm/pkg/bpmn/sub_process.go`; `zenbpm/docs/reference/bpmn/variable-mapping.md` | none: the payload is sent with the completion only, and a task without output mappings loses it without an error. Documented first among the deviations; examples and test models declare output mappings (D13) | none wanted: the rule is intended (question 5) |
| 5 | *Closed at the pin by #1006.* A publication answered `201` without naming the instance it started or reached | `publishMessage` and `PublishMessageResult` in `zenbpm/openapi/api.yaml` at `cb4b5592` | the instance id is read from the answer (D38) | done (E12.1) |
| 6 | No message buffering, time to live, message id or duplicate detection; a message nothing waits for is dropped with `404` | `PublishMessage`, `publishCorrelatedMessageByName` in `zenbpm/internal/cluster/node.go`; request body of `publishMessage` in `zenbpm/openapi/api.yaml` | the future fails with `ZenBpmException.NotWaiting`; an optional retry window; `messageId` and `messageTTL` are not supported (D25) | buffering with a time to live, and a message id (E12.7) |
| 7 | A correlation key that matches no waiting instance falls back to a message start event of the same name and starts a new instance | `publishCorrelatedMessageByName` in `zenbpm/internal/cluster/node.go` (the fallback logs a warning); since #1006 the answer says `started` | a warning in the log that names the new instance; the reference page warns against using one message name for a start event and a catch event (D25) | a strict publication that never falls back (E12.7) |
| 8 | *Closed at the pin by #1007.* Start messages of one name that arrived at the same moment lost starts: some were answered `201` and started nothing | fifty starts at once: 7 instances at v1.11.0, 50 at `cb4b5592` (see [the pin](../README.md#the-engine-the-plan-is-written-against)) | none; publications are sent in parallel (D38); held by a test in S5.2.1 | done |
| 9 | No event tells a client that a user task was created, changed or cancelled; the stream never pushes a terminated job | no such call in `zenbpm/openapi/api.yaml` or `zenbpm/pkg/zenclient/proto/zenbpm.proto`; `zenbpm/docs/reference/bpmn/execution-listeners.md` (listeners run before the job exists and not on cancellation) | polling: a task is seen up to one poll interval late; each look lists every active user task; a payload changed elsewhere, by another application instance or another branch of the process, or by naming another task of the same row, is not delivered as `update` (D17, D20) | user-task events on the stream (E12.2); not for now, see the answer to question 4 |
| 10 | A user task has an assignee and nothing else: candidate groups are read but not exposed; candidate users, due date, follow-up date, priority and form key are not read | `zenbpm/pkg/bpmn/model/extensions/assignment_definition.go`; `zenbpm/pkg/bpmn/task_handler.go`; `Job` in `zenbpm/openapi/api.yaml` | the meta keys are absent; the modification commands for them throw `UnsupportedOperationException` (D20, D21) | user-task attributes on the job (E12.3); not supported for now, see the answer to question 2 |
| 11 | A user task cannot be updated beyond its assignee and has no variables of its own; its `inputVariables` are a copy of the scope from the moment it was created | `assignJob` in `zenbpm/openapi/api.yaml`; no other job update call; `createJob` in `zenbpm/pkg/bpmn/jobs.go`. Clearing the assignee, once part of this row, is documented since #1008 | payload changes go to the instance's variables; `ClearPayloadTaskCmd` is refused; unassign sends an empty assignee; the payload is built from both sources, with two limits (D20) | task-local variables (E12.3) |
| 12 | A pushed job lacks the process definition key, the `bpmnProcessId`, the element instance key and the business key | `WaitingJob` in `zenbpm/pkg/zenclient/proto/zenbpm.proto`; `Job` in `zenbpm/openapi/api.yaml` | one cached read of the instance per process instance; one read of the job when the element instance is asked for (D11) | the fields on `WaitingJob` and `Job` (E12.4) |
| 13 | A sub-process and a multi-instance body are process instance rows of their own, so a job names a row the caller never started | `ProcessInstanceProcessType` and `parentProcessInstanceKey` in `zenbpm/openapi/api.yaml`; `zenbpm/pkg/bpmn/sub_process.go` | the adapter walks to the owning instance (D12) | the owning instance key on the job (E12.4) |
| 14 | A job has one attempt unless the model or the engine configuration says otherwise, so the first failure is an incident | `DefaultRetries` in `zenbpm/internal/config/config.go`; `zenbpm/docs/reference/jobs.md` | documented; `failTask` sends what the command or the job says (D15) | none needed; a configuration choice |
| 15 | Locks live in the memory of the partition leader and belong to the stream: after a leader change, an engine restart or the end of the client's stream, every open job is handed out again at once | `removeClient` in `zenbpm/internal/cluster/jobmanager/server.go`; `zenbpm/docs/reference/jobs.md`; VanillaBP adapter GAPS 2; tried | a repeat for the application instance that still holds the task is adopted without a second handler call; on another instance it is a new delivery (D40); handlers must expect repeats; measured again in S4.3.2 | durable locks |
| 16 | A locked job counts against the client's cap of active jobs until it is completed or failed or its lock lapses, also when the handler has returned and the task is still open | `capacityLocked` in `zenbpm/internal/cluster/jobmanager/server.go`; VanillaBP adapter GAPS 28; tried | the cap is raised by the tasks that are open after their handler returned (D42), up to the engine's maximum of 1000. The lock maximum of D9 alone would not help: the engine hands the oldest job out first, which is the forgotten one again. Measured again in S4.3.1 | a way to hold a job without a slot |
| 17 | A subscription cannot name the variables it wants; a job carries every variable of its scope | `StreamSubscriptionRequest` in `zenbpm/pkg/zenclient/proto/zenbpm.proto` | `payloadDescription` is applied in the adapter (D16) | a variable filter on the subscription |
| 18 | A deployment is one file with one process; there is no deployment entity, no deployment time and no atomic bundle | `createProcessDefinition` in `zenbpm/openapi/api.yaml`; `zenbpm/docs/reference/bpmn/bpmn-engine.md` | resources are sent one by one; `deploymentKey` lists the definition keys; a bundle can be left half deployed, and an older definition sent again becomes the latest version unless it has a version tag (D28) | a multi-resource deployment |
| 19 | A start at an element takes a definition key only, and there is no message start at an element | `StartProcessInstanceOnElements` in `zenbpm/openapi/api.yaml` | one more read for the latest definition (D23); `StartProcessByMessageAtElementCmd` is refused, as in the Camunda 8 adapter | `bpmnProcessId` on the call |
| 20 | Time cannot be moved as a whole: a test can make waiting timers due earlier (#1009), but `now()`, timestamps, locks and retry backoffs stay on the real time; cycles with dates and cron cycles do not keep their rhythm; there is no test mode for the JVM | `POST /system/v1/timers/advance` in `zenbpm/openapi/system.yaml` at `cb4b5592`; `zenbpm/docs/reference/bpmn/supported-elements/events/timer-events.md`, "Testing processes with timers" | `supportsTimeTravel()` is `true`, `timePasses` uses the call (D33); the limits are documented; the timer contract suite runs | none wanted: a movable clock was considered and not chosen (question 6) |
| 21 | Numbers are held as 64-bit floats, and a request with more than 4 MiB of variables is answered `500`, as is a list whose rows have more together | VanillaBP adapter GAPS 26, `ZenNode.CreateInstance` in `zenbpm/internal/cluster/node.go` | documented (D31); measured again in S4.2.1; the list of user tasks is read in smaller pages (D17) | exact integers; the full request limit on the internal call |
| 22 | Script tasks, plain tasks, conditional, escalation, compensation and cancel events, complex gateways and loops do not deploy or do not run | `zenbpm/docs/reference/bpmn/supported-elements/index.mdx`; `zenbpm/pkg/bpmn/unsupported_elements_test.go` | none; the deployment fails with the engine's message. A model written for another engine may need changes. | per element |
| 23 | A read may be answered by a follower that has not yet seen a write of a moment ago | VanillaBP adapter GAPS 20, `zenbpm/internal/cluster/node.go` | the lookups of D11 and the test assertions repeat until a deadline; measured again in S2.1.3 | read-your-writes for a client |
| 24 | A client cannot subscribe to every job type, nor by element id | `StreamSubscriptionRequest.job_type` in `zenbpm/pkg/zenclient/proto/zenbpm.proto` | an `EXTERNAL` subscription without `taskDescriptionKey` is refused; the element id is not accepted as a fallback for it (D8) | a wildcard subscription |
| 25 | An answer `404` or `500` to a start at an element or a publication does not mean that nothing happened: when the message was taken or the instance created and the next step failed, the engine answers with that step's error and names no instance | tried with a call activity to a process that is not deployed: the publication was answered `404`, and the instance had taken the message and was `failed`; VanillaBP adapter GAPS 29 | the exception text says so; none of these calls is repeated (D7, D23, D25, D38) | the instance key in the error, or `201` with a failed instance as at a start by definition (E12.11) |
| 26 | The lock of a job that was terminated can still be extended, and it holds its slot meanwhile | `extendLock` in `zenbpm/internal/cluster/jobmanager/server.go` asks only the table of locks; tried; VanillaBP adapter decision 40 | the lock keeper reads the job in each round and stops when it is no longer active (D9) | drop the lock when a job is terminated (E12.12) |
| 27 | *Closed at the pin by #1011.* A decision whose result is not an object was answered `500`: `COLLECT` and `RULE ORDER` tables, a table whose single output has no name, a literal expression with a string or number | `EvaluateDecision` in `zenbpm/internal/rest/server.go`; the same decisions at `cb4b5592` and at `a1c174fe` (see [the pin](../README.md#the-engine-the-plan-is-written-against)) | none; lists and bare values are mapped (D29); held by the tests of S9.1.2 | done (E12.13) |
| 28 | One active subscription for a message name and correlation key: a second instance that waits for the same pair ends in state `failed` with an incident | unique index in `zenbpm/internal/sql/migrations/0001_schema.up.sql`; VanillaBP adapter GAPS 23; tried | none; a start answered with a failed instance is logged as a warning (D22) | several subscriptions for one pair |
| 29 | A business key can be given only at a start by definition | request bodies of `publishMessage` and `/modify/start-process-instance` in `zenbpm/openapi/api.yaml` | the restriction `businessKey` is refused for the other starts (D22) | `businessKey` on both calls |
| 30 | A task of a multi-instance element receives its item and its mapped inputs, and no other variable of the process | `zenbpm/pkg/bpmn/multi_instance.go`; VanillaBP adapter GAPS 31; tried | passed on as it is for service tasks (D16); a user task's payload shows the other variables too, since it reads the row (D20) | an iteration that sees the variables around it |

## 2. Where ZenBPM carries more than Camunda 8

| What | Evidence | Adapter behaviour (planned) |
|---|---|---|
| A BPMN error on a user task | `failJob` with `errorCode` in `zenbpm/openapi/api.yaml`; the Camunda 8 adapter throws in `C8CamundaClientUserTaskCompletionApiImpl.completeTaskByError`; it supports the error only for job-based user tasks | `UserTaskCompletionApi.completeTaskByError` works (D19) |
| A business key at start | `businessKey` of `createProcessInstance` in `zenbpm/openapi/api.yaml` | the restriction `businessKey` is supported at start and on subscriptions (D22) |
| A start that answers after the instance has run to its first wait | `zenbpm/openapi/api.yaml`, the `ProcessInstance` answer with `activeElementInstances` | none needed; tests need no wait after a start |
| A completion that can be repeated | `completeJob` in `zenbpm/openapi/api.yaml` | a completion repeated after a timeout is safe |

## 3. Deviations an application sees (draft of the reference page section)

Each entry will name the test that holds the behaviour once that test exists.

**A completed task's payload reaches the process only through output mappings.** ZenBPM passes the variables
of a completion to the process only where an output mapping of the task names them. The adapter sends the payload
with the completion and adds nothing. A task without output mappings completes without an error, and its payload
is not in the process afterwards. Declare an output mapping for every variable a task hands back. This holds for
models moved from Camunda 8 as well: they may deploy unchanged, and still need the mappings. (Gap 4)

**Signals are not available, and ZenBPM does not plan them.** `SignalApi.sendSignal` fails. A model with a signal
catch, throw or boundary event is refused at deployment. A signal start or end event is not refused: it runs as a
plain start or end event. (Gap 1)

**An error does not always mean that nothing happened.** When a start or a message is answered with an error
because the next step of the process failed, the instance may exist and the message may be used up. When the answer
is lost, the exception says that the outcome is unknown. The adapter repeats neither, except that a correlation is published again while `correlation.retry-window` is open. Check the engine before you
repeat such a call. (Gap 25)

**A collected decision result keeps its output names.** For a `COLLECT` or `RULE ORDER` table with one named output
Camunda 8 returns a list of values; ZenBPM returns a list of objects with one entry each. `asType` with a scalar type
gives the value, and `asMap` the object. A table with a single result has its name in the same way. An object with one entry that comes from a literal
expression, or from an output without a name, stays an object for `asType` too. (D29)

**A date in the result of a decision is no date.** The engine returns the inside of the library it computes with. Let the model return a text, with `string(...)`. (Gap 42)

**A decision with a dot in its id needs a version tag.** Without one `a.b` is the decision `b` of the DMN file `a`. (Gap 43)

**A DMN file belongs in front of the process that asks its decisions** in a bundle, and a version tag does not keep an older file from becoming the latest version again when it is deployed once more. (Gap 18)

**Two instances cannot wait for the same message name and correlation key.** The second one fails with an incident.
(Gap 28)

**A business key can be set only at a start by definition.** At a start by message or at an element the restriction
is refused. (Gap 29)

**A preflight check is not supported.** A command with `PREFLIGHT_CHECK` is refused; it does not run. (D41)

**Tenants are not available.** A `tenantId` on a command or subscription is accepted and ignored, without an error or a warning. Nothing separates tenants: an application that passes different tenants shares definitions, instances and tasks among them. (Gap 2)

**The engine is not secured.** Put it behind a proxy and point the adapter at the proxy. (Gap 3)

**A message that nothing waits for is an error.** Camunda 8 keeps such a message for its time to live; ZenBPM
drops it. Correlate after the process has reached its wait state, or set `correlation.retry-window`. (Gap 6)

**Do not reuse a message name for a start event and a catch event.** A correlation whose key matches no waiting
instance would start a new instance. The adapter writes a warning when that happened. (Gap 7)

**User tasks arrive with a delay.** A user task is delivered within one poll interval of its creation, and its
cancellation is reported within one poll interval. A payload that another application instance or another branch of
the process changed is not delivered again. An application without user tasks sets
`user-tasks.delivery-strategy` to `DISABLED`: the adapter then does not poll and refuses a subscription for user
tasks. (Gap 9)

**User tasks have an assignee only.** No candidate users or groups, no due or follow-up date, no priority, no form
key. The commands that change them throw `UnsupportedOperationException`. (Gap 10)

**A user task's payload is not its own.** It is the variables of the process instance, or of the sub-process or
multi-instance element the task is in. Updating a task's payload changes variables that every other task there
sees. An input mapping whose target has the name of a process variable does not appear in the payload. An output
mapping of the task still reads the value from before an update, so complete the task with what you changed. A
change in a sub-process leaves it only where the sub-process maps the variable, and a change at a multi-instance
element is lost at its end. The item of an iteration cannot be changed. (Gap 11)

**A service-task subscription needs a job type.** A subscription without `taskDescriptionKey` is refused, and an
element id in its place receives nothing. Give each application job types of its own: a type shared with another
application works, but each job may be handed back and forth first.
(Gap 24)

**A failed task without retries in the model is an incident at once.** Set `retries` on the task definition, or
`JOBS_DEFAULT_RETRIES` on the engine. (Gap 14)

**A task may be delivered more than once.** After an engine leader change, a broken connection, a restart of the
application or a lost lock, another application instance can receive a task that is still being worked on. Handlers
must be safe to repeat. (Gap 15)

**Open tasks are limited by the engine.** One application instance can hold at most 1000 open service tasks of a job
type (`JOB_MANAGER_MAX_ACTIVE_JOBS_CAP` of the engine). Beyond that, no further task of the type arrives until one
is completed. (Gap 16)

**A service task in a multi-instance element sees its item and its mapped inputs only.** Declare an input mapping
for every other variable the handler needs. (Gap 30)

**A bundle is not deployed atomically.** (Gap 18)

**Large integers lose precision.** Send an id above 2^53 as a string. (Gap 21)

**In tests, `timePasses` moves the timers and not the time.** Every waiting timer on the engine comes due earlier by
the duration, whichever test started it. `now()` in an expression, timestamps, locks and retry backoffs stay on
the real time. A cycle fires once per call. The engine must run in its test mode, as the container of the testing
module does. (Gap 20)

**The engine answers before the sub-processes and called processes have run.** An application that reads right behind a start or a completion
may find the instance still on its way. In a process test the testing module waits. (Gap 38)
