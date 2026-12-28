# 03. Deviations and gaps (draft)

This is the draft of the future `GAPS.md`, followed by the draft of the user-facing deviations section.

A gap is something the Process Engine API promises, or the Camunda 8 adapter offers, that ZenBPM does not carry as
it is at the pinned commit `cb4b5592`. Each row names the evidence in the engine source, read at `b04e7d0f`
(v1.11.0) unless it says otherwise, what the adapter does instead, and the engine change that would close the gap. Every adapter behaviour below is *planned*: no row is
measured by a test of this adapter yet. Rows 5 and 8 are closed at the pin and stay for their numbers. Rows 15, 16, 21 and 23 rest on measurements of the VanillaBP adapter and
are measured again in the story named.

D*n* points to [02-design-decisions.md](02-design-decisions.md), E12.*n* to
[../plan/epic-12-engine-enablement.md](../plan/epic-12-engine-enablement.md).

## 1. Gaps

| # | Gap | Evidence | Adapter behaviour (planned) | Engine change which would close it |
|---|---|---|---|---|
| 1 | No signals: no signal event of any kind and no call to send one | `zenbpm/docs/reference/bpmn/supported-elements/index.mdx`; `zenbpm/pkg/bpmn/unsupported_elements_test.go`; no signal path in `zenbpm/openapi/api.yaml` | `sendSignal` fails with `UnsupportedOperationException` (D26); the signal scenario of the contract suite is skipped | signal events and a broadcast call (E12.6); not planned, see the answer to question 7 |
| 2 | No tenants | no tenant field in `zenbpm/openapi/api.yaml` or `zenbpm/pkg/zenclient/proto/zenbpm.proto` | `tenantId` is accepted and silently ignored on every command and subscription; nothing separates tenants (D27) | tenants (E12.9) |
| 3 | No authentication and no TLS | `zenbpm/internal/rest/server.go` (middleware); `zenbpm/internal/grpc/server.go` (interceptors) | none; the adapter can be pointed at a proxy (D34) | authentication and TLS (E12.10) |
| 4 | Variables sent with a completion reach the process only through output mappings; a sub-process hands its variables to its parent the same way | `PropagateOnlyMappedOutputs` in `zenbpm/pkg/bpmn/runtime/varholder.go`, called from `zenbpm/pkg/bpmn/jobs_api.go` and `zenbpm/pkg/bpmn/sub_process.go`; `zenbpm/docs/reference/bpmn/variable-mapping.md` | none: the payload is sent with the completion only, and a task without output mappings loses it without an error. Documented first among the deviations; examples and test models declare output mappings (D13) | none wanted: the rule is intended (question 5) |
| 5 | *Closed at the pin by #1006.* A publication answered `201` without naming the instance it started or reached | `publishMessage` and `PublishMessageResult` in `zenbpm/openapi/api.yaml` at `cb4b5592` | the instance id is read from the answer (D38) | done (E12.1) |
| 6 | No message buffering, time to live, message id or duplicate detection; a message nothing waits for is dropped with `404` | `PublishMessage`, `publishCorrelatedMessageByName` in `zenbpm/internal/cluster/node.go`; request body of `publishMessage` in `zenbpm/openapi/api.yaml` | the future fails with `NoMatchingSubscriptionException`; an optional retry window; `messageId` and `messageTTL` are not supported (D25) | buffering with a time to live, and a message id (E12.7) |
| 7 | A correlation key that matches no waiting instance falls back to a message start event of the same name and starts a new instance | `publishCorrelatedMessageByName` in `zenbpm/internal/cluster/node.go` (the fallback logs a warning); since #1006 the answer says `started` | a warning in the log that names the new instance; the reference page warns against using one message name for a start event and a catch event (D25) | a strict publication that never falls back (E12.7) |
| 8 | *Closed at the pin by #1007.* Start messages of one name that arrived at the same moment lost starts: some were answered `201` and started nothing | fifty starts at once: 7 instances at v1.11.0, 50 at `cb4b5592` (see [the pin](../README.md#the-engine-the-plan-is-written-against)) | none; publications are sent in parallel (D38); held by a test in S5.2.1 | done |
| 9 | No event tells a client that a user task was created, changed or cancelled; the stream never pushes a terminated job | no such call in `zenbpm/openapi/api.yaml` or `zenbpm/pkg/zenclient/proto/zenbpm.proto`; `zenbpm/docs/reference/bpmn/execution-listeners.md` (listeners run before the job exists and not on cancellation) | polling: a task is seen up to one poll interval late; each look lists every active user task (D17) | user-task events on the stream (E12.2); not for now, see the answer to question 4 |
| 10 | A user task has an assignee and nothing else: candidate groups are read but not exposed; candidate users, due date, follow-up date, priority and form key are not read | `zenbpm/pkg/bpmn/model/extensions/assignment_definition.go`; `zenbpm/pkg/bpmn/task_handler.go`; `Job` in `zenbpm/openapi/api.yaml` | the meta keys are absent; the modification commands for them throw `UnsupportedOperationException` (D20, D21) | user-task attributes on the job (E12.3); not supported for now, see the answer to question 2 |
| 11 | A user task cannot be updated beyond its assignee and has no variables of its own | `assignJob` in `zenbpm/openapi/api.yaml`; no other job update call. Clearing the assignee, once part of this row, is documented since #1008 | payload changes go to the instance's variables; `ClearPayloadTaskCmd` is refused; unassign sends an empty assignee (D20) | task-local variables (E12.3) |
| 12 | A pushed job lacks the process definition key, the `bpmnProcessId`, the element instance key and the business key | `WaitingJob` in `zenbpm/pkg/zenclient/proto/zenbpm.proto`; `Job` in `zenbpm/openapi/api.yaml` | one cached read of the instance per process instance; one read of the job when the element instance is asked for (D11) | the fields on `WaitingJob` and `Job` (E12.4) |
| 13 | A sub-process and a multi-instance body are process instance rows of their own, so a job names a row the caller never started | `ProcessInstanceProcessType` and `parentProcessInstanceKey` in `zenbpm/openapi/api.yaml`; `zenbpm/pkg/bpmn/sub_process.go` | the adapter walks to the owning instance (D12) | the owning instance key on the job (E12.4) |
| 14 | A job has one attempt unless the model or the engine configuration says otherwise, so the first failure is an incident | `DefaultRetries` in `zenbpm/internal/config/config.go`; `zenbpm/docs/reference/jobs.md` | documented; `failTask` sends what the command or the job says (D15) | none needed; a configuration choice |
| 15 | Locks live in the memory of the partition leader; after a leader change every locked job is pushed again | `zenbpm/docs/reference/jobs.md`; VanillaBP adapter GAPS 2 | a second push of an open task terminates the first delivery with `delete` and delivers again; handlers must expect repeats; measured again in S4.3.2 | durable locks |
| 16 | A locked job counts against the client's cap of active jobs until its lock lapses, also when the handler has returned and the task is still open | `capacityLocked` in `zenbpm/internal/cluster/jobmanager/server.go`; VanillaBP adapter GAPS 28 | `service-tasks.max-active-jobs` must cover the tasks an application holds open at once; the lock maximum of D9 frees forgotten ones; measured again in S4.3.1 | a way to hold a job without a slot |
| 17 | A subscription cannot name the variables it wants; a job carries every variable of its scope | `StreamSubscriptionRequest` in `zenbpm/pkg/zenclient/proto/zenbpm.proto` | `payloadDescription` is applied in the adapter (D16) | a variable filter on the subscription |
| 18 | A deployment is one file with one process; there is no deployment entity, no deployment time and no atomic bundle | `createProcessDefinition` in `zenbpm/openapi/api.yaml`; `zenbpm/docs/reference/bpmn/bpmn-engine.md` | resources are sent one by one; `deploymentKey` lists the definition keys; a bundle can be left half deployed (D28) | a multi-resource deployment |
| 19 | A start at an element takes a definition key only, and there is no message start at an element | `StartProcessInstanceOnElements` in `zenbpm/openapi/api.yaml` | one more read for the latest definition (D23); `StartProcessByMessageAtElementCmd` is refused, as in the Camunda 8 adapter | `bpmnProcessId` on the call |
| 20 | Time cannot be moved as a whole: a test can make waiting timers due earlier (#1009), but `now()`, timestamps, locks and retry backoffs stay on the real time; cycles with dates and cron cycles do not keep their rhythm; there is no test mode for the JVM | `POST /system/v1/timers/advance` in `zenbpm/openapi/system.yaml` at `cb4b5592`; `zenbpm/docs/reference/bpmn/supported-elements/events/timer-events.md`, "Testing processes with timers" | `supportsTimeTravel()` is `true`, `timePasses` uses the call (D33); the limits are documented; the timer contract suite runs | none wanted: a movable clock was considered and not chosen (question 6) |
| 21 | Numbers are held as 64-bit floats, and a request with more than 4 MiB of variables is answered `500` | VanillaBP adapter GAPS 26, `ZenNode.CreateInstance` in `zenbpm/internal/cluster/node.go` | documented (D31); measured again in S4.2.1 | exact integers; the full request limit on the internal call |
| 22 | Script tasks, plain tasks, conditional, escalation, compensation and cancel events, complex gateways and loops do not deploy or do not run | `zenbpm/docs/reference/bpmn/supported-elements/index.mdx`; `zenbpm/pkg/bpmn/unsupported_elements_test.go` | none; the deployment fails with the engine's message. A model written for another engine may need changes. | per element |
| 23 | A read may be answered by a follower that has not yet seen a write of a moment ago | VanillaBP adapter GAPS 20, `zenbpm/internal/cluster/node.go` | the lookups of D11 and the test assertions repeat until a deadline; measured again in S2.1.3 | read-your-writes for a client |
| 24 | A client cannot subscribe to every job type | `StreamSubscriptionRequest.job_type` in `zenbpm/pkg/zenclient/proto/zenbpm.proto` | an `EXTERNAL` subscription without `taskDescriptionKey` is refused (D8) | a wildcard subscription |

## 2. Where ZenBPM carries more than Camunda 8

| What | Evidence | Adapter behaviour (planned) |
|---|---|---|
| A BPMN error on a user task | `failJob` with `errorCode` in `zenbpm/openapi/api.yaml`; the Camunda 8 adapter throws in `C8CamundaClientUserTaskCompletionApiImpl.completeTaskByError` | `UserTaskCompletionApi.completeTaskByError` works (D19) |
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

**Signals are not available, and ZenBPM does not plan them.** `SignalApi.sendSignal` fails. A process model with a signal event is refused by the
engine at deployment. (Gap 1)

**Tenants are not available.** A `tenantId` on a command or subscription is accepted and ignored, without an error or a warning. Nothing separates tenants: an application that passes different tenants shares definitions, instances and tasks among them. (Gap 2)

**The engine is not secured.** Put it behind a proxy and point the adapter at the proxy. (Gap 3)

**A message that nothing waits for is an error.** Camunda 8 keeps such a message for its time to live; ZenBPM
drops it. Correlate after the process has reached its wait state, or set `correlation.retry-window`. (Gap 6)

**Do not reuse a message name for a start event and a catch event.** A correlation whose key matches no waiting
instance would start a new instance. The adapter writes a warning when that happened. (Gap 7)

**User tasks arrive with a delay.** A user task is delivered within one poll interval of its creation, and its
cancellation is reported within one poll interval. An application without user tasks sets
`user-tasks.delivery-strategy` to `DISABLED`: the adapter then does not poll and refuses a subscription for user
tasks. (Gap 9)

**User tasks have an assignee only.** No candidate users or groups, no due or follow-up date, no priority, no form
key. The commands that change them throw `UnsupportedOperationException`. (Gap 10)

**A user task's payload is the process instance's variables.** Updating a task's payload changes variables that
other tasks of the same instance see. (Gap 11)

**A service-task subscription needs a job type.** A subscription without `taskDescriptionKey` is refused.
(Gap 24)

**A failed task without retries in the model is an incident at once.** Set `retries` on the task definition, or
`JOBS_DEFAULT_RETRIES` on the engine. (Gap 14)

**A task may be delivered more than once.** After an engine leader change, or when a lock is lost, the same task
is delivered again. Handlers must be safe to repeat. (Gap 15)

**Open tasks use capacity.** A service task that was delivered and not yet completed holds one of
`service-tasks.max-active-jobs`. (Gap 16)

**A bundle is not deployed atomically.** (Gap 18)

**Large integers lose precision.** Send an id above 2^53 as a string. (Gap 21)

**In tests, `timePasses` moves the timers and not the time.** Every waiting timer on the engine comes due earlier by
the duration, whichever test started it. `now()` in an expression, timestamps, locks and retry backoffs stay on
the real time. A cycle fires once per call. The engine must run in its test mode, as the container of the testing
module does. (Gap 20)
