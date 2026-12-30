# Epic 06: User tasks

**Goal.** `TaskSubscriptionApi` for `TaskType.USER`, `UserTaskCompletionApi` and `UserTaskModificationApi`.

**Done when.** A handler subscribed to user tasks learns of new, reassigned and cancelled tasks within one poll
interval; a task is completed or ended with a BPMN error; its assignee and payload are changed.

*Met on 2026-12-30,* each part on the engine. A test calls the look itself, so "within one poll interval" is "at the next look"; the starter brings the interval (E07).

- learns of new tasks: `UserTaskDeliveryIT`, "a user task is delivered once over five looks, with its assignee, its payload and what its meta says"
- learns of reassigned ones: `UserTaskDeliveryIT`, "an assignment made at the engine is told at the next look, and so is its end"
- learns of cancelled ones: `UserTaskTerminationIT`, "the task of a cancelled instance is terminated at the next look, once, with what the application was told of it"
- a task is completed: `UserTaskCompletionIT`, "the instance moves on with what the output mappings name, and the task ends once"
- ended with a BPMN error: `UserTaskCompletionIT`, "an error leaves the task by the event that catches it"
- its assignee is changed: `UserTaskModificationIT`, "the next delivery has the new assignee, and none after the assignment is taken back"
- its payload is changed: `UserTaskModificationIT`, "the next delivery has the updated variable and lacks the deleted ones, and so has the instance"

All of it together, with nothing but the interfaces of the API and its `UserTaskSupport` as the handler: `UserTaskProcessIT`. Its second test is the demo of milestone M3.

**Contract references.** D8, D13, D17 to D21, D39. G9, G10, G11.

**Model to follow.** `PullUserTaskDelivery.kt`, `C8CamundaClientUserTaskCompletionApiImpl.kt` and
`C8CamundaClientUserTaskModificationApiImpl.kt` of the Camunda 8 adapter; `ZenBpmUserTaskPoller.java` of the
VanillaBP adapter for what the engine's job list does in practice (its decision 12).

## F6.1 Delivery

### S6.1.1 Poller

- [x] **Depends on:** S4.1.3.

**Instructions**

1. Implement `PullUserTaskDelivery.refresh()` as [architecture 01, section 4.3](../architecture/01-architecture.md) shows: list active jobs of each configured job type, every page; keep `USER_TASK` jobs without a listener event type; match subscriptions by element id and restrictions.
2. Deliver a new task with reason `create`. The payload is the current variables of its instance row, plus the job's input variables whose names the instance lacks, without names deleted through this application instance; for a row of type `multiInstance` the input variables win (D20). It is filtered by `payloadDescription`.
3. Remember deliveries by task and subscription (D17). Do not deliver an unchanged task again. Deliver a task whose assignee changed with reason `assign`.
4. Extend `ZenBpmTaskSubscriptionApiImpl` to accept `USER` subscriptions; `taskDescriptionKey` may be `null`. With strategy `DISABLED`, refuse them with `UnsupportedOperationException` that names the property (D17).
5. A handler that throws does not end the look. Offer its task again with growing pauses.
6. One look at a time: a look that is still running when the next is due makes the next one skip.

**Tests**

- A user task is delivered once over five looks, with reason `create`, its assignee and its payload.
- A subscription for another element id does not receive it.
- After an unsubscription and a new subscription, the open tasks are delivered to the new one.
- The tasks of a multi-instance element each have their own item in the payload, also when the process has a variable of the item's name.
- With two tasks, a handler that throws for the first does not keep the second from being delivered.
- A variable changed in the instance after the task was created has its current value in the payload; an input mapping with a name of its own is there as well.
- A listener job on a user task is not delivered as a user task.
- A user task with its own `taskDefinition` type is delivered only when that type is configured.
- Three hundred active tasks are all delivered: paging works.
- With strategy `DISABLED`, a `USER` subscription fails and names the property, and no request for user-task jobs reaches the engine.

**Note from E04, 2026-12-29.** `ZenBpmTaskSubscriptionApiImpl` refuses `USER` with "not delivered yet"; open it here. Its key check is for `EXTERNAL` only and has to stay so. A
delivery hears of subscriptions through `TaskSubscriptionListener`, and `ConcurrentSubscriptionRepository` serves both kinds. `JobEnricher` finds the owning instance for a job of either kind;
hand the one of the service tasks over, so that both remember together. `toTaskInformation` in `TaskInformationExtensions.kt` is for a job of the stream; a `JobRef` needs one of its own, with the element
instance key it already has.
`OpenDeliveries` and `OpenDelivery` are about a job of the stream, with a lock and a token, and a user task has neither. What carries over is their rule: ending a task is one step that one caller wins, the
winner calls the termination handler, `complete` means that the task ended as the application asked, and everything else is `delete` (decision 40). `ZenBpmServiceTaskCompletionApiImpl` has the look at the job
after an answer `500`, which a user task needs as well.

**Notes of 2026-12-30** (decided by the Implementor)

- *Delivered "by task and subscription"* (item 3): a task has one subscription at a time, the oldest that accepts it, and another one gets it anew. Subscriptions are compared by identity, because an
  application that registers the same handler again has an equal one. `ConcurrentSubscriptionRepository` therefore removes the very subscription that is ended, if it is there. Decision 17.
- *The pauses of item 5 count looks* and not seconds: 1, 2, 4 and so on up to 64. The core has no clock of its own, and a pause that is no multiple of the interval would say little. A process instance that cannot be read gets the same pauses. A read
  without an answer ends the look.
- *All pages of all types are read before the first handler runs*, because a handler that completes its task would shift the pages.
- *Without deleted names* (item 2) comes with S6.3.2, where they are deleted.
- *`retries` and `topicName` are not in the meta* of a user task (decision 21), and a blank `taskDescriptionKey` is refused (decision 18).
- The matching of the restrictions is shared with the service tasks: `ServiceTaskRestrictions.kt` is `TaskRestrictions.kt` now.

**Evidence.** `PullUserTaskDeliveryTest` (20 tests), `UserTaskDeliveryIT` (14, on the engine), `ZenBpmTaskSubscriptionApiImplTest` (3 new, one of them for two keys), `ConcurrentSubscriptionRepositoryTest` and `JobEnricherTest` (1 new each). Gap 9 is measured, and the open part of gap 30.
34 mutants. 29 were killed at once. One condition was redundant and is gone, and four needed a better test: the stop between two handlers, the stop during a read (two), and a restriction the job answers without a read.

### S6.1.2 Termination

- [x] **Depends on:** S6.1.1.

**Instructions**

1. After each complete look, read every delivered task it did not see by its key: `active` changes nothing, `completed` terminates with `complete`, anything else with `delete` (D17).
2. If a look fails on one page, or a read fails, terminate nothing for it.
3. Remember the key of an ended task until two complete looks do not list it, and do not deliver it meanwhile.

**Tests**

- Cancelling the instance terminates its task at the next look.
- A task left by an interrupting boundary event is terminated.
- A task completed directly at the engine is terminated with `complete`.
- A failed look terminates nothing; the next look is correct.
- With a local HTTP server: a task that a page skips but whose job is `active` is not terminated, and an ended task that is listed once more is not delivered.

**Notes of 2026-12-30** (decided by the Implementor)

- *"Anything else with `delete`"* (item 1) excludes a state this version does not know, which proves nothing. A `404` ends a task only when the next look finds the same: a node that lags behind answers so.
- *Item 3 would have lost a task.* An error nobody catches makes the job `failed`, and when its incident is resolved the same job, with the same key, is `active` again (tried, and tested on the engine). Suppressing the key for as long as it is listed would never deliver it. So only `completed` and
  `terminated` are final; any other task that is listed again is read by its key after two seconds, and delivered with `create` when it is active. Decision 17.
- *The two complete looks* have to begin after the end, and to follow each other.
- *The local HTTP server* stands in front of the real engine and changes single answers (`LaggingEngine`), so that everything else is as the engine does it.

**Evidence.** `UserTaskTerminationIT` (9 tests, on the engine, four of them with old or missing answers), `PullUserTaskDeliveryTest` (12 more). Gap 23 is extended. 24 mutants: 19 killed at once, two after a better test (a job that is there again between two answers that it is not; an outage
said at every look). One changes nothing (a revived task looked up again). Two concern a task that a command ends while the look delivers it, and die with the tests of S6.2.1.

## F6.2 Completion

### S6.2.1 Complete

- [x] **Depends on:** S6.1.1, S4.2.1.

**Instructions**

1. Implement `ZenBpmUserTaskCompletionApiImpl.completeTask`: read the job and refuse one that is not an active user task (D19); complete with the payload in one call (D13); deactivate; terminate with `complete`.

**Tests**

- The instance moves on and has what the task's output mappings name.
- The task is not terminated a second time by the next look.
- The key of a service task is refused.

**Note from E03, 2026-12-29.** Commands run through `EngineCommands.execute`, here and in F6.3. What the adapter does not support, as the modifications of S6.3.3, is
thrown by the call before anything is sent; what the engine answers fails the future (decision 41).

**Notes of 2026-12-30** (decided by the Implementor)

- *"Refuse one that is not an active user task"*: refused is what is no user task. One that has ended is left to the engine, which accepts a completion that is repeated, so that an application may repeat after a lost answer. Decision 19.
- *"Read the job"*: not for a task that this application instance has delivered, which is known to be a user task. That saves a request for nearly every completion.
- *"Deactivate; terminate with `complete`"* while the handler of the task runs: the look calls the termination handler when the handler has returned, and the future does not wait for it. Otherwise a handler that waits for its own completion would hang or hear of the end of a task it is just storing. Decision 17.
- *New gap 37*: a user task beside a branch that failed at a step cannot be completed until the incident is resolved.
- The look at the job after a `500` is shared with the service tasks now (`TaskJobs.kt`).

**Evidence.** `ZenBpmUserTaskCompletionApiImplTest` (33 tests), `UserTaskCompletionIT` (6, on the engine). Gap 4 is extended, gap 37 is new. 30 mutants. 26 were killed at once, among them the two left over from S6.1.2. One needed a better test (a list that is older than the end), and
three showed state the code did not need: a flag that the end is being told, which the count of commands under way says already (two), and a separate case for commands without looks. The flag and the case are gone.

### S6.2.2 BPMN error

- [x] **Depends on:** S6.2.1.

**Instructions**

1. Implement `completeTaskByError` with `POST /jobs/{key}/fail` and the error code.

**Tests**

- The instance leaves by the error boundary event on the user task.

**Notes of 2026-12-30** (decided by the Implementor)

- *An error is accepted whether an event catches it or not*, and ends the task with `complete`. One that nobody catches leaves a failed job, and its task comes again when the incident is resolved, also when that happens before the next look.
- *A lost answer* fails the future with `OutcomeUnknown`: a user task has no delivery token, so the engine could not tell a repeated error from a second one. The next look finds out.
- *After a `500` with an ended job* the reason is `delete`, and the text says that nothing proves this command did it, as decision 14 has it for a task without a token.

**Evidence.** `ZenBpmUserTaskCompletionApiImplTest` (9 more, 42 in all), `UserTaskCompletionIT` (4 more, on the engine: caught, not caught and resolved at once, a next step that fails, a branch that failed elsewhere). 8 mutants, all killed.

## F6.3 Modification

### S6.3.1 Assignment

- [x] **Depends on:** S6.1.1.

**Instructions**

1. Implement `update` for `AssignTaskCmd` with `POST /jobs/{key}/assign`, after reading the job and refusing one that is not an active user task (D20). The same check precedes every modification.
2. Mark the task so that the next look delivers it again with reason `assign`.
3. Implement `update` for `UnassignTaskCmd` with the same call and an empty assignee (D20; answer to question 3). Read a task without an assignee from both forms the engine uses: an absent `assignee` and an empty one (D21).

**Tests**

- The key of a service task is refused and its job is unchanged.
- After the command, the next delivery has reason `assign` and the new assignee in its meta.
- An assignment made directly at the engine is seen at the next look as well.
- After `UnassignTaskCmd`, the next delivery has reason `assign` and no assignee in its meta. This holds the engine behaviour of question 3, documented since #1008.
- A task whose model names no assignee is delivered with no assignee in its meta.

**Notes of 2026-12-30** (decided by the Implementor)

- *Item 2, "mark the task"*: there is no mark. The look compares the assignee with the one that was told and finds every change by itself. A mark would deliver the old assignee when the list is older than the command. A command that sets the assignee the task already has therefore delivers nothing. Decision 20.
- *A blank name in `AssignTaskCmd`* is refused by the call: the engine would take it for the end of the assignment.
- *A task that has ended* is refused with `Gone`, since the engine assigns it all the same (tested). A race remains between the read and the call.
- *A task the engine does not know* for two seconds fails the future, and does not end the task here. The looks settle that (decision 17).

**Evidence.** `ZenBpmUserTaskModificationApiImplTest` (9 tests), `UserTaskModificationIT` (3, on the engine). Two tests of the story were there already: `UserTaskDeliveryIT` ("an assignment made at the engine is told at the next look, and so is its end"; "a task whose model names no assignee, or whose
expression gives none, has none in its meta"). 8 mutants, all killed.

### S6.3.2 Payload

- [x] **Depends on:** S6.3.1.

**Instructions**

1. `UpdatePayloadTaskCmd`: `PATCH` the variables of the task's instance row.
2. `DeletePayloadTaskCmd`: one `DELETE` per name. Remember the names until the task ends, and forget one that is set again (D20). A `404` for a name counts as done.
3. Mark the task for a delivery with reason `update`.

**Tests**

- The next delivery contains the updated variable and lacks the deleted one, though the job's input variables still hold it.
- Deleting three names of which the second does not exist deletes the other two and succeeds.
- An input mapping onto the name of a process variable is hidden by it. This measures the limit in G11.
- The process instance has the same change: the payload is not local to the task. This measures G11.

**Note from the reviews of E02, 2026-12-29.** Both calls make the engine read the instance first, in a cluster from a node that may lag
behind (gap 23). A `404` is therefore not final right behind the write that made the instance or the variable: a deletion that answers
`false` for a name this adapter set a moment ago has not deleted it. Decide here whether to read until the change is visible.

**Notes of 2026-12-30** (decided by the Implementor)

- *The question of the note above*: the deletion is repeated for two seconds, and only for a name this application instance set less than two seconds before. For every other name a `404` is done. The look after a change may read an old payload as well, so it is read once more two seconds after the change and
  delivered again only if it differs from what the handler was given.
- *"Forget one that is set again"* (item 2) is not needed: the names hide only the copy in the job, never the row. A variable that is set again is in the row.
- *What belongs to one iteration of a multi-instance element* is refused before anything is sent: the `PATCH` would succeed, and the next delivery would not contain the updated variable, against the first test of the story.
- *"The process instance has the same change"* is true for a task directly in the instance. In a sub-process or at a multi-instance element it is the row of that. Gap 11 has the four limits, and the text in architecture 03 is corrected.
- *A change whose answer never came* fails the future and is told if the second read finds it.

**Evidence.** `ZenBpmUserTaskModificationApiImplTest` (20 more), `UserTaskModificationIT` (6 more, on the engine). Gap 11 is measured, gap 23 extended. 25 mutants, 24 killed at once, and one after a better test (a second change must not
make the adapter forget what it set just before).

### S6.3.3 Unsupported modifications

- [x] **Depends on:** S6.3.1.

**Instructions**

1. Throw `UnsupportedOperationException` naming gap 10 or 11 for: every candidate user and group command, every date command, `ClearPayloadTaskCmd`.
2. Check a `CompositeModifyTaskCmd` as a whole before the first call (D20).

**Tests**

- Unit: each unsupported command throws.
- A composite of an assignment and a due date throws and leaves the assignee unchanged.

**Notes of 2026-12-30** (decided by the Implementor)

- *"Naming gap 10 or 11"* (item 1): the texts say in words what ZenBPM does not have. A source file must not cite a gap (`CitationConventionTest`), and an application could not look the number up.
- *A kind of command this version does not know* is refused as well: the API leaves room for more.
- *A composite that fails in the middle* says what was done before, with the names of the variables and without values or persons. Nothing is taken back.

**Evidence.** `ZenBpmUserTaskModificationApiImplTest` (15 kinds of command, each alone, in a composite and nested; 5 more for composites), `UserTaskModificationIT` (2 more, on the engine). Gap 10 is measured, gap 2 extended. 15 mutants,
14 killed at once, and one after a better assertion (the text must not count the part that failed among those done).

## Answers to the reviews of E06, 2026-12-30

Three independent reviews, all complete, no blocker: twenty distinct findings, all valid. Nineteen are followed, and one is answered with a documented limit.

**Changed in the code**

- *A page of user tasks above 4 MiB stopped the delivery and every termination for good.* It is read again in smaller pages, down to single jobs, and a job that is too large even alone is passed over and named (decision 17, gap 21).
  `PullUserTaskDeliveryTest` (four tests under "Lists the engine refuses because of their size"), `UserTaskDeliveryIT` ("tasks whose variables are too many for one page are delivered all the same, and their ends are told"; "a task that is too large even alone is named, and the others are delivered").
- *A command that came too late told the wrong reason.* It found the task ended and told `delete`, while the command that had ended it still waited for its answer. The end now waits for the last command under way (decision 17). `ZenBpmUserTaskCompletionApiImplTest` ("a command that comes too late
  leaves the end to the one that made it"; "when no command ended the task the last one tells what the others learned").
- *A task that came again hid an input the application had deleted before,* although the engine had mapped it anew. `PullUserTaskDeliveryTest` and `UserTaskTerminationIT` ("a task that comes again ...").
- *The second look at a payload compared hash codes of 32 bits,* which are the same for payloads as simple as two swapped flags. It compares SHA-256 digests. `ZenBpmUserTaskModificationApiImplTest` ("a late correction is told however alike the two payloads are").
- *A composite with a value that cannot be written as JSON* had changed the assignee before it failed. All values are checked first (decision 20). `ZenBpmUserTaskModificationApiImplTest`, `UserTaskModificationIT`.
- *A row that could not be read* let a change through that may belong to a single iteration. Nothing is changed then. `ZenBpmUserTaskModificationApiImplTest` ("nothing is changed while nobody knows whether a variable belongs to one iteration").
- *A deletion of what was set a moment ago* succeeded when every node answered `404`. It fails, and a second deletion right behind a successful one still succeeds. `ZenBpmUserTaskModificationApiImplTest` (two tests).
- *Ending a subscription a second time* removed an equal one that had taken its place. Only the very subscription goes (decision 8). `ConcurrentSubscriptionRepositoryTest`.
- *An end that waited for its handler was told after `close()`.* Nobody is told any more. `ZenBpmUserTaskCompletionApiImplTest`.
- *`refresh()` of a closed delivery* forgot the tasks of the next one. It does nothing. `PullUserTaskDeliveryTest`.

**Changed in tests and documents**

- The engine test that gap 23 cites for "a task that ended is not delivered while an old list still has it" passed without the code it is about, because the instance ended with the task. One of its instances now outlives the task, and the mutant fails.
- New tests for what was right and held by nothing: all pages before the first handler; a task that is completed while the look reads whether it came again; completing beside a branch whose job failed (gap 37).
- The unit tests of the delivery and the modification run on a clock that only the test moves.
- Decision 20 and gap 23 say that a list older than the one before it tells the former assignee once more; decisions 18 and 21 say what the pipeline decided; the table of analysis 02 no longer promises `topicName` and `taskState`; a comment and a test title say which look passes a task over.

**Answered with a limit.** A change of the payload is told to the task the command names, and not to other open tasks of the same row. The engine marks no change, and the application that makes one knows it; an `update` for every parallel task and every iteration would be more than the API asks for. Decision 20 and
gaps 9 and 11 say so.

Twenty-two mutants of the fixes. Twenty were killed at once, one of them by a hang, and two after a test for the end of a list that is read in parts.

**Build** with the fixes, on four cores: `./mvnw clean verify` green, 785 unit tests and 245 engine tests, none skipped.
