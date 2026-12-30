# 02. The Process Engine API held against ZenBPM

Every promise of the API, version 1.8, with the engine call that carries it and a grade:

- **SUPPORTED**: the engine carries it.
- **PARTIAL**: it works with a stated difference or with extra work in the adapter.
- **MISSING**: the engine has no counterpart; the adapter refuses the call.

D*n* points to a decision in [../architecture/02-design-decisions.md](../architecture/02-design-decisions.md),
G*n* to a gap in [../architecture/03-deviations-and-gaps.md](../architecture/03-deviations-and-gaps.md).
API classes live under `process-engine-api/api/src/main/kotlin/dev/bpmcrafters/processengineapi/`.

## 1. Starting processes: `process/StartProcessApi`

| Command | Engine call | Grade | See |
|---|---|---|---|
| `StartProcessByDefinitionCmd` | `POST /process-instances` with `bpmnProcessId`; the latest version starts | SUPPORTED | D22 |
| `StartProcessByDefinitionAtElementCmd` | `GET /process-definitions` for the latest definition key, then `POST /modify/start-process-instance` | SUPPORTED, two calls | D23, G19, G25 |
| `StartProcessByMessageCmd` | `POST /messages` without a correlation key. The answer names the started instance. | SUPPORTED | D38 |
| `StartProcessByMessageAtElementCmd` | none | MISSING | G19 |

`ProcessInformation.instanceId` is the instance key as a string. `meta` carries `processDefinitionId` (the
definition key), `processDefinitionKey` (the `bpmnProcessId`) and `processInstanceId`, as the Camunda 8 adapter
does, without `tenantId`. A start by message has `processInstanceId` only, because the engine's answer names no
definition (D38).

Restrictions: `processDefinitionKey` (accepted and ignored, as in the Camunda 8 adapter) and `businessKey`
(passed to the engine at a start by definition, refused at the others, G29; the Camunda 8 adapter has no
counterpart). `tenantId` is accepted and silently ignored (D27).

## 2. Messages: `correlation/CorrelationApi`

| Element | Engine call | Grade | See |
|---|---|---|---|
| `CorrelateMessageCmd` with `messageName`, payload and `Correlation.correlationKey` | `POST /messages` | PARTIAL | D25 |
| Nothing waits for the message | the engine answers `404` and drops the message; Camunda 8 would buffer it for its time to live | PARTIAL | G6 |
| The key matches nothing but a start event of that name exists | the engine starts a new instance and answers `started`; the adapter logs a warning | PARTIAL, a hazard | D25, G7 |
| `Correlation.correlationVariable` | not used; the engine reads the key expression from the model | as in the Camunda 8 adapter | |
| Restrictions `messageId`, `messageTTL` | none | MISSING | G6 |
| Restriction `tenantId` | none; accepted and silently ignored | MISSING | D27, G2 |

## 3. Signals: `correlation/SignalApi`

| Element | Engine call | Grade | See |
|---|---|---|---|
| `SendSignalCmd` | none; a model with a signal catch, throw or boundary event does not deploy | MISSING | D26, G1 |

## 4. Deployment: `deploy/DeploymentApi`

| Element | Engine call | Grade | See |
|---|---|---|---|
| `DeployBundleCommand.resources`, BPMN | `POST /process-definitions`, one request per resource | PARTIAL: not atomic | D28, G18 |
| `DeployBundleCommand.resources`, DMN | `POST /dmn-resource-definitions`, one request per resource | PARTIAL: not atomic | D28 |
| Other resources (forms) | none | MISSING | D28 |
| `DeployBundleCommand.tenantId` | none; accepted and silently ignored | MISSING | D27, G2 |
| `DeploymentInformation.deploymentKey` | the engine has no deployment; the adapter returns the definition keys | PARTIAL | D28, G18 |
| `DeploymentInformation.deploymentTime` | none; `null`, as in the Camunda 8 adapter | PARTIAL | |

## 5. Task subscription: `task/TaskSubscriptionApi`

| Element | Engine call | Grade | See |
|---|---|---|---|
| `SubscribeForTaskCmd`, `TaskType.EXTERNAL`, with `taskDescriptionKey` | a stream subscription for that job type | SUPPORTED | D8 |
| `TaskType.EXTERNAL` without `taskDescriptionKey` | none; the engine has no subscription to all types | MISSING | D8, G24 |
| `taskDescriptionKey` for `EXTERNAL`, the element id as a fallback | none; the engine subscribes by job type only | MISSING | D8, G24 |
| `SubscribeForTaskCmd`, `TaskType.USER` | no events; the adapter polls `GET /jobs`, or refuses the subscription when user-task delivery is `DISABLED` | PARTIAL: delayed by the poll interval; payload changes made elsewhere are not delivered | D17, G9 |
| `taskDescriptionKey` for user tasks | compared with the element id, as in the Camunda 8 adapter | SUPPORTED | D18 |
| `payloadDescription` | the engine sends every variable; the adapter filters | PARTIAL | D16, G17 |
| `UnsubscribeFromTaskCmd` | `TYPE_UNSUBSCRIBE` when no other subscription uses the job type | SUPPORTED | D8 |
| Termination handler | called on completion, on failure, when the lock is lost, when the lock keeper finds the job ended, and when a look finds a user task gone | SUPPORTED | D9, D17 |

Restrictions on a subscription, all compared in the adapter after it has the job:

| Restriction | Source of the value | Grade |
|---|---|---|
| `processInstanceId` | the owning instance of the job | PARTIAL: needs a read for jobs in sub-processes (D12, G13) |
| `processDefinitionKey` | `bpmnProcessId` of the instance | PARTIAL: one cached read per instance (D11, G12) |
| `processDefinitionId` | definition key of the instance | PARTIAL: same read |
| `activityId` | `element_id` of the job | SUPPORTED |
| `executionId`, `activityInstanceId` | `elementInstanceKey`, from `GET /jobs/{key}` | PARTIAL: one more read, only when asked for |
| `workerLockDurationInMilliseconds` | sets `lock_duration_ms` of the subscription; the longest wins among subscriptions of one type (D8); without effect on user tasks, which have no lock | PARTIAL |
| `tenantId`, `withoutTenantId` | none; accepted and silently ignored | MISSING (D27) |
| `businessKey` | `businessKey` of the owning instance | SUPPORTED by the same read; the Camunda 8 adapter has no counterpart |

## 6. Service tasks: `task/ServiceTaskCompletionApi`

| Command | Engine call | Grade | See |
|---|---|---|---|
| `CompleteTaskCmd` | `POST /jobs/{key}/complete` | SUPPORTED | D13 |
| `CompleteTaskCmd` payload | sent with the completion; the engine passes on only what an output mapping of the task names, and the adapter adds nothing | PARTIAL: lost without an error where the model has no output mappings | D13, G4 |
| `CompleteTaskByErrorCmd` | `POST /jobs/{key}/fail` with `errorCode`, `message` and `variables` | SUPPORTED | D14 |
| `FailTaskCmd` with `reason`, `retryCount`, `retryBackoff` | `POST /jobs/{key}/fail` with `retries`, `retryBackoff` and the delivery token | SUPPORTED | D15, G14 |
| `FailTaskCmd.errorDetails` | none; appended to the message | PARTIAL | D15 |

## 7. User tasks: `task/UserTaskCompletionApi`, `task/UserTaskModificationApi`

| Command | Engine call | Grade | See |
|---|---|---|---|
| `CompleteTaskCmd` | `POST /jobs/{key}/complete`, payload handled as for service tasks | SUPPORTED | D19, D13 |
| `CompleteTaskByErrorCmd` | `POST /jobs/{key}/fail` with `errorCode`. The Camunda 8 adapter throws `UnsupportedOperationException` here, except for job-based user tasks. | SUPPORTED | D19 |
| `AssignTaskCmd` | `POST /jobs/{key}/assign` | SUPPORTED | D20 |
| `UnassignTaskCmd` | `POST /jobs/{key}/assign` with an empty assignee, which clears it | SUPPORTED | D20, question 3 |
| `UpdatePayloadTaskCmd` | `PATCH /process-instances/{key}/variables`; the variables belong to the instance, not to the task | PARTIAL | D20, G11 |
| `DeletePayloadTaskCmd` | `DELETE /process-instances/{key}/variables/{name}`, one call per name | PARTIAL | D20, G11 |
| `ClearPayloadTaskCmd` | none that is safe: it would delete the variables of the instance | MISSING | D20 |
| `AddCandidateGroupTaskCmd`, `RemoveCandidateGroupTaskCmd`, `SetCandidateGroupsTaskCmd`, `ClearCandidateGroupsTaskCmd` | none | MISSING | D20, G10 |
| `AddCandidateUserTaskCmd`, `RemoveCandidateUserTaskCmd`, `SetCandidateUsersTaskCmd`, `ClearCandidateUsersTaskCmd` | none | MISSING | D20, G10 |
| `SetDueDateTaskCmd`, `ClearDueDateTaskCmd`, `SetFollowUpDateTaskCmd`, `ClearFollowUpDateTaskCmd` | none | MISSING | D20, G10 |
| `CompositeModifyTaskCmd` | each nested command as above; refused as a whole when one part is unsupported | PARTIAL | D20 |

## 8. Task information: `task/TaskInformation`

`taskId` is the job key as a string, for both task types.

| Meta key | Service task | User task | Source |
|---|---|---|---|
| `processInstanceId` | yes | yes | owning instance (D12) |
| `processDefinitionKey` | yes | yes | `bpmnProcessId`, cached instance read (D11) |
| `processDefinitionId` | yes | yes | definition key, same read |
| `activityId` | yes | yes | `element_id` / `elementId` |
| `activityInstanceId`, `executionId` | on request | yes | `elementInstanceKey`; the REST job has it, the stream job does not |
| `businessKey` | yes | yes | owning instance |
| `topicName` | yes | no (decision 21) | job type |
| `retries` | yes | no | job |
| `creationDate` | yes | yes | `created_at` / `createdAt` |
| `assignee` | no | yes | job |
| `taskState` | no | no: a task that is delivered is active | job state |
| header values | yes, prefixed `header.` | yes, prefixed `header.` | `headers` / `taskHeaders` |
| `reason` | `create` | `create`, `assign`, `update`; `complete` and `delete` on termination | adapter |
| `tenantId` | never | never | G2 |
| `candidateUsers`, `candidateGroups`, `dueDate`, `followUpDate`, `formKey`, `priority`, `taskName`, `processName` | never | never | G10 |

## 9. Decisions: `decision/EvaluateDecisionApi`

| Element | Engine call | Grade | See |
|---|---|---|---|
| `DecisionByRefEvaluationCommand.decisionRef` and payload | `POST /decision-definitions/{decisionId}/evaluate` with `bindingType: latest` | SUPPORTED | D29 |
| Restriction `processDefinitionVersionTag` | `bindingType: versionTag` with `versionTag` | SUPPORTED | D29 |
| `DecisionEvaluationResult.asSingle`, `asList`, `meta` | `decisionOutput`; the first entry of `evaluatedDecisions`; `decisionInstanceKey` | SUPPORTED | D29 |
| `DecisionEvaluationOutput.asType`, `asMap` | the application's converter, from the JSON of the answer | SUPPORTED | D29, D31 |
| Restrictions `tenantId`, `withoutTenantId` | none; accepted and silently ignored | MISSING | D27 |

## 10. Lifecycle and execution mode

| Element | Carried by | Grade | See |
|---|---|---|---|
| `lifecycle/ProcessApplicationLifecycle` phases | the adapter alone: the stream and the poller start at `RUNNING` and stop at `STOPPING` | SUPPORTED | D30 |
| `ExecutionMode` on commands | `DEFAULT` and `ASYNC` on the command executor, `SYNC` on the caller's thread; `PREFLIGHT_CHECK` is refused | PARTIAL | D41 |
| `MetaInfoAware.meta` | not implemented in the Camunda 8 adapter (`TODO`); the adapter returns an empty `MetaInfo` | as in the Camunda 8 adapter | |
| `task/TaskExecutionObserver` | passed to `AbstractTaskSubscriptionApiImpl`; both completion APIs wrapped in `ObservedServiceTaskCompletionApi` and `ObservedUserTaskCompletionApi` (S4.1.1, S7.1.2) | SUPPORTED | |

## 11. The contract suites

Suites live in `process-engine-api-testing/contract/src/main/kotlin/dev/bpmcrafters/processengineapi/testing/contract/suite/`.
The models they run are supplied by the adapter, so a ZenBPM model can differ from the Camunda 8 one. What stands under "Expected on ZenBPM" was measured on 2026-12-30; the runners are in `zenbpm-testing`, package `testing.contract`.

| Suite | Scenario | Expected on ZenBPM | See |
|---|---|---|---|
| `ExternalTaskCompatibilitySuite` | delivers and completes an external task | passes | |
| | completes an external task with a BPMN error | passes | |
| `UserTaskProcessCompatibilitySuite` | deploys, starts and observes a user-task process | passes | |
| | completes a user task and finishes the process | passes | |
| `UserTaskAssignmentCompatibilitySuite` | exposes the initial assignment | passes: the suite asserts on the assignee only | |
| | exposes a changed assignment | passes: it assigns, updates the process and task payload, and reads both back | D20 |
| `MessageAndSignalCompatibilitySuite` | correlates a message to the waiting process | passes only with a model whose second wait state is not a signal event: the suite's model continues to a signal catch event, which does not deploy | G1 |
| | delivers a signal to the waiting process | cannot pass, and is skipped by name | G1 |
| `AlternateStartCompatibilitySuite` | starts a process by message | passes, without a wait behind the deployment on one node; a cluster was not tried | D38 |
| | starts a process at an element | passes | |
| `TimerCompatibilitySuite` | triggers a timer when engine time advances | passes, on an engine in test mode | D33, G20 |

The testing interfaces the adapter implements are in
`process-engine-api-testing/core/src/main/kotlin/dev/bpmcrafters/processengineapi/testing/api/`:

| Interface | Carried by | Grade |
|---|---|---|
| `ProcessTestRuntimeApis` | the eight API implementations of the adapter | SUPPORTED |
| `ProcessTestQueryApi.findUserTasks`, `findExternalTasks` | `GET /jobs` for each row of the instances: a sub-process has a row of its own (decision 49) | SUPPORTED |
| `ProcessTestQueryApi.getProcessInformation` | `GET /process-instances/{key}` | SUPPORTED |
| `ProcessTestAssertApi.processWaitsInElement` | `activeElementInstances` of `GET /process-instances/{key}`, for each row of the instance | SUPPORTED |
| `ProcessTestAssertApi.processHasPassed`, `processHasPassedInOrder`, `processHasNotPassed` | `GET /process-instances/{key}/history`, for each row; passed means entered (decision 49) | SUPPORTED |
| `ProcessTestAssertApi.processIsFinished` | `state` of the instance | SUPPORTED |
| `ProcessTestAssertApi.processHasIncidents` | `GET /process-instances/{key}/incidents`, for each row: the outer one does not list those of a sub-process | SUPPORTED |
| `ProcessTestAssertApi.processWaitsInUserTask`, `userTaskIsSelected`, `externalTaskIsSelected` | `GET /jobs`, among the instances the context started; fails on none and on more than one (D33) | SUPPORTED |
| `ProcessTestPayloadApi.updateProcessPayload`, `getProcessPayload`, `getTaskPayload` | `PATCH` and `GET` of the instance; the payload rule of D20 for a task | SUPPORTED |
| `ProcessTestCapabilities.supportsTimeTravel`, `timePasses` | `POST /system/v1/timers/advance` | PARTIAL: the timers move, the time does not (D33, G20) |

## 12. Types without an engine part

These API types are used by the adapter as they are, or are application-side helpers. Nothing in the engine
corresponds to them, and none is a risk.

| Type | Role |
|---|---|
| `PayloadSupplier`, `CorrelationSupplier`, `Empty`, `NamedResource` | value carriers of the commands |
| `StartProcessCommand`, `DecisionEvaluationCommand`, `ChangeAssignmentModifyTaskCmd`, `ChangeDatesModifyTaskCmd`, `ChangePayloadModifyTaskCmd` | base types of the commands listed above |
| `DecisionEvaluationResult`, `DecisionEvaluationOutput` | implemented by the adapter over the engine's answer (S9.1.2) |
| `CommonRestrictions`, `RestrictionsBuilder`, `RestrictionAware`, `ExecutionModeAware` | restriction keys and checks; the supported keys are in sections 1 to 9 |
| `TaskHandler`, `TaskTerminationHandler`, `CompositeTaskHandler`, `CompositeTaskTerminationHandler` | the application's callbacks; called by the two deliveries |
| `TaskExecutionOutcome` (`Completed`, `BpmnError`, `Failed`, `Thrown`), `TaskExecutionCleanup` | observation of task execution in `process-engine-api-impl` |
| `UserTaskSupport`, `AssignmentDetector` | an application-side store of delivered user tasks. It relies on a delivery for a new or changed task and a termination for a removed one, which D17 provides, except for a payload changed elsewhere (G9). |
| `ProcessApplicationLifecycleContext`, `ProcessApplicationLifecycleParticipant`, `ProcessApplicationPhase`, `TaskSubscriptionRegistrationContext` | lifecycle types; used by the starter (D30) |

## 13. Summary

| Grade | Count | Which |
|---|---|---|
| SUPPORTED | most of the surface | start by definition, at element and by message, service tasks, user-task completion and error, assignment, lifecycle |
| PARTIAL | 6 areas | correlation, deployment bundles, user-task delivery, completion payload, decisions, time in tests |
| MISSING | 4 areas | signals, tenants, user-task candidates and dates, subscription to all job types |

Two things this adapter carries that the Camunda 8 adapter does not: a BPMN error on every user task (there only
for job-based ones), and a business key at start.
