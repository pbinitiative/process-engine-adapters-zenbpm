# Epic 06: User tasks

**Goal.** `TaskSubscriptionApi` for `TaskType.USER`, `UserTaskCompletionApi` and `UserTaskModificationApi`.

**Done when.** A handler subscribed to user tasks learns of new, reassigned and cancelled tasks within one poll
interval; a task is completed or ended with a BPMN error; its assignee and payload are changed.

**Contract references.** D13, D17 to D21. G9, G10, G11.

**Model to follow.** `PullUserTaskDelivery.kt`, `C8CamundaClientUserTaskCompletionApiImpl.kt` and
`C8CamundaClientUserTaskModificationApiImpl.kt` of the Camunda 8 adapter; `ZenBpmUserTaskPoller.java` of the
VanillaBP adapter for what the engine's job list does in practice (its decision 12).

## F6.1 Delivery

### S6.1.1 Poller

- [ ] **Depends on:** S4.1.3.

**Instructions**

1. Implement `PullUserTaskDelivery.refresh()` as [architecture 01, section 4.3](../architecture/01-architecture.md) shows: list active jobs of each configured job type, every page; keep `USER_TASK` jobs without a listener event type; match subscriptions by element id and restrictions.
2. Deliver a new task with reason `create`. The payload is the job's input variables overlaid with the current variables of its instance row, filtered by `payloadDescription`.
3. Do not deliver an unchanged task again. Deliver a task whose assignee changed with reason `assign`.
4. Extend `ZenBpmTaskSubscriptionApiImpl` to accept `USER` subscriptions; `taskDescriptionKey` may be `null`. With strategy `DISABLED`, refuse them with `UnsupportedOperationException` that names the property (D17).
5. One look at a time: a look that is still running when the next is due makes the next one skip.

**Tests**

- A user task is delivered once over five looks, with reason `create`, its assignee and its payload.
- A subscription for another element id does not receive it.
- A listener job on a user task is not delivered as a user task.
- A user task with its own `taskDefinition` type is delivered only when that type is configured.
- Three hundred active tasks are all delivered: paging works.
- With strategy `DISABLED`, a `USER` subscription fails and names the property, and no request for user-task jobs reaches the engine.

### S6.1.2 Termination

- [ ] **Depends on:** S6.1.1.

**Instructions**

1. After each look, terminate with reason `delete` every delivered task that the look did not see.
2. If a look fails on one page, terminate nothing in that look.

**Tests**

- Cancelling the instance terminates its task at the next look.
- A task left by an interrupting boundary event is terminated.
- A failed look terminates nothing; the next look is correct.

## F6.2 Completion

### S6.2.1 Complete

- [ ] **Depends on:** S6.1.1, S4.2.1.

**Instructions**

1. Implement `ZenBpmUserTaskCompletionApiImpl.completeTask`: read the job and refuse one that is not an active user task (D19); complete with the payload in one call (D13); deactivate; terminate with `complete`.

**Tests**

- The instance moves on and has what the task's output mappings name.
- The task is not terminated a second time by the next look.
- The key of a service task is refused.

### S6.2.2 BPMN error

- [ ] **Depends on:** S6.2.1.

**Instructions**

1. Implement `completeTaskByError` with `POST /jobs/{key}/fail` and the error code.

**Tests**

- The instance leaves by the error boundary event on the user task.

## F6.3 Modification

### S6.3.1 Assignment

- [ ] **Depends on:** S6.1.1.

**Instructions**

1. Implement `update` for `AssignTaskCmd` with `POST /jobs/{key}/assign`.
2. Mark the task so that the next look delivers it again with reason `assign`.
3. Implement `update` for `UnassignTaskCmd` with the same call and an empty assignee (D20; answer to question 3). Read a task without an assignee from both forms the engine uses: an absent `assignee` and an empty one (D21).

**Tests**

- After the command, the next delivery has reason `assign` and the new assignee in its meta.
- An assignment made directly at the engine is seen at the next look as well.
- After `UnassignTaskCmd`, the next delivery has reason `assign` and no assignee in its meta. This holds the engine behaviour of question 3, documented since #1008.
- A task whose model names no assignee is delivered with no assignee in its meta.

### S6.3.2 Payload

- [ ] **Depends on:** S6.3.1.

**Instructions**

1. `UpdatePayloadTaskCmd`: `PATCH` the variables of the task's instance row.
2. `DeletePayloadTaskCmd`: one `DELETE` per name.
3. Mark the task for a delivery with reason `update`.

**Tests**

- The next delivery contains the updated variable and lacks the deleted one.
- The process instance has the same change: the payload is not local to the task. This measures G11.

### S6.3.3 Unsupported modifications

- [ ] **Depends on:** S6.3.1.

**Instructions**

1. Throw `UnsupportedOperationException` naming gap 10 or 11 for: every candidate user and group command, every date command, `ClearPayloadTaskCmd`.
2. Check a `CompositeModifyTaskCmd` as a whole before the first call (D20).

**Tests**

- Unit: each unsupported command throws.
- A composite of an assignment and a due date throws and leaves the assignee unchanged.
