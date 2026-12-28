# Epic 04: Service tasks

**Goal.** `TaskSubscriptionApi` for `TaskType.EXTERNAL` and `ServiceTaskCompletionApi`.

**Done when.** A handler subscribed to a job type receives its tasks and can complete them with a payload, fail
them with retries, and end them with a BPMN error; a task held open keeps its lock.

**Contract references.** D5, D8 to D16. G4, G12 to G17, G21, G24.

**Model to follow.** `SubscribingServiceTaskDelivery.kt` and `C8ExternalServiceTaskCompletionApiImpl.kt` of the
Camunda 8 adapter; `AbstractTaskSubscriptionApiImpl` and `SubscriptionRepository` of `process-engine-api-impl`.

## F4.1 Subscription and delivery

### S4.1.1 Subscription API

- [ ] **Depends on:** S2.2.1.

**Instructions**

1. Implement `ZenBpmTaskSubscriptionApiImpl` on `AbstractTaskSubscriptionApiImpl`.
2. Supported restrictions are those of [analysis 02, section 5](../analysis/02-api-requirements-mapping.md); an unsupported key is refused at registration. `tenantId` and `withoutTenantId` are accepted and ignored in the matching (D27).
3. Refuse an `EXTERNAL` subscription without `taskDescriptionKey` (D8).
4. Tell the delivery about added and removed subscriptions.

**Tests**

- Unit: each supported key is accepted; an unknown key is refused; a subscription restricted to a tenant receives a task as one without the restriction.
- Unit: a subscription without a job type is refused.

### S4.1.2 Delivery from the stream

- [ ] **Depends on:** S4.1.1, S3.2.1.

**Instructions**

1. Implement `SubscribingServiceTaskDelivery`: one stream subscription per distinct job type, with the lock time of the configuration or of `workerLockDurationInMilliseconds`, and the active-job cap.
2. On a pushed job: build `TaskInformation`, filter the payload by `payloadDescription` (D16), activate the subscription for the task, call the handler with reason `create`.
3. When the handler throws: fail the job with one retry less and the configured backoff, deactivate, call the termination handler with `delete`.
4. Unsubscribe a job type when its last subscription is removed.

**Tests**

- A handler receives a task with the whole payload, with a named subset, and with none.
- A throwing handler leads to a second delivery after the backoff when the model allows two attempts.
- After `unsubscribe` no task is delivered.

### S4.1.3 Enrichment and restriction matching

- [ ] **Depends on:** S4.1.2.

**Instructions**

1. Implement `JobEnricher`: read and cache the instance of a job; walk to the owning instance (D12); read the job for the element instance key only when asked (D11). Repeat a read that does not find a fresh instance (G23).
2. Match restrictions after enrichment. Fail an unmatched job back with unchanged retries and a backoff of one second (D10).
3. Fill the meta of [analysis 02, section 8](../analysis/02-api-requirements-mapping.md).

**Tests**

- Two subscriptions for one job type, restricted to different processes, each receive only their own tasks.
- A task with no matching subscription is delivered later to a subscription that is added afterwards.
- A task inside an embedded sub-process carries the `processInstanceId` returned at start. This measures G13.
- A task inside a called process carries the called instance's id.
- The instance is read once for ten tasks of the same instance.

## F4.2 Completion

### S4.2.1 Complete with payload

- [ ] **Depends on:** S4.1.3.

**Instructions**

1. Implement `completeTask`: complete the job with the payload in one call (D13), release the lock keeper, deactivate the subscription, call the termination handler with `complete`.
2. Complete the future when the engine has answered. A job that is gone fails the future and terminates the task with `delete`.

**Tests**

- For a model with output mappings, the mapped variables are in the instance after completion, and no other name of the payload is.
- For a task in a sub-process, a mapped variable reaches the owning instance only where an output mapping of the sub-process names it as well.
- For a model without output mappings, the completion succeeds and no name of the payload is in the instance; the job's `outputVariables` hold the payload. This measures G4.
- One request reaches the engine per completion.
- Completing twice fails the second future and changes nothing.
- An integer above 2^53 in the payload comes back rounded. This measures G21.

### S4.2.2 BPMN error

- [ ] **Depends on:** S4.2.1.

**Instructions**

1. Implement `completeTaskByError` as D14 says, then release, deactivate and terminate as in S4.2.1.

**Tests**

- The instance leaves by the error boundary event that catches the code, and the payload reaches it.
- A code nothing catches raises an incident.

### S4.2.3 Fail and retry

- [ ] **Depends on:** S4.2.1.

**Instructions**

1. Implement `failTask` as D15 says: retries and backoff from the command, else from the job and the configuration; the delivery token; `errorDetails` appended to the reason.

**Tests**

- A failed task with retries left is delivered again after the backoff, with `retries` one lower in its meta.
- A failed task with no retries left raises an incident.
- `retryCount` and `retryBackoff` of the command override the defaults.
- A model without `retries` raises an incident at the first failure. This measures G14.

## F4.3 Locks

### S4.3.1 Lock keeper

- [ ] **Depends on:** S2.2.3, S4.2.1.

**Instructions**

1. Implement `JobLockKeeper`: from delivery, extend each open job's lock at half its lock time; stop on completion, failure or error; stop after `service-tasks.max-lock-time` and then terminate the task with `delete` (D9).
2. Stop all extensions at `STOPPING`.

**Tests**

- A task completed after three lock times is accepted and was delivered once.
- A task never completed is terminated with `delete` after the maximum and is then delivered again.
- With a cap of two and two open tasks, a third task is not delivered until one is completed. This measures G16.

### S4.3.2 Lost locks and repeats

- [ ] **Depends on:** S4.3.1.

**Instructions**

1. When a job that is still open is pushed again, terminate the first delivery with `delete` and deliver again.
2. When an extension answers that the lock is lost, terminate with `delete` and stop extending.
3. A completion for a task whose lock was lost is still sent; the engine accepts it if the job is still active.

**Tests**

- After the engine container restarts while a task is open, the task is delivered again and the first delivery is terminated. This measures G15.
- The late completion of the first delivery succeeds if it arrives before the second one's.
