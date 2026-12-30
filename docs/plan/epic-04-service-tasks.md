# Epic 04: Service tasks

**Goal.** `TaskSubscriptionApi` for `TaskType.EXTERNAL` and `ServiceTaskCompletionApi`.

**Done when.** A handler subscribed to a job type receives its tasks and can complete them with a payload, fail
them with retries, and end them with a BPMN error; a task held open keeps its lock.

*Met on 2026-12-30,* each part on the engine:

- receives its tasks: `ServiceTaskDeliveryIT` and `ServiceTaskMatchingIT`
- completes them with a payload: `ServiceTaskCompletionIT`, "the variables an output mapping names are in the instance, and no other name of the payload is"
- fails them with retries: `ServiceTaskFailureIT`, "a failed task comes again after its pause, with one retry less"
- ends them with a BPMN error: `ServiceTaskFailureIT`, "an error leaves by the event that catches it, which hands on the variables it maps"
- keeps the lock of a task held open: `ServiceTaskLockIT`, "a task that is completed after three lock times is accepted, and was delivered once"

The demo of milestone M2 is `ServiceTaskProcessIT`. It deploys and starts a process, completes its first task and ends the second with an error that is caught, through the interfaces of the API alone.

**Contract references.** D5, D7, D8 to D16, D39, D40, D42. G4, G12 to G17, G21, G24, G26.

**Model to follow.** `SubscribingServiceTaskDelivery.kt` and `C8ExternalServiceTaskCompletionApiImpl.kt` of the
Camunda 8 adapter; `AbstractTaskSubscriptionApiImpl` and `SubscriptionRepository` of `process-engine-api-impl`.

## F4.1 Subscription and delivery

### S4.1.1 Subscription API

- [x] **Depends on:** S2.2.1.

**Instructions**

1. Implement `ZenBpmTaskSubscriptionApiImpl` on `AbstractTaskSubscriptionApiImpl`, and pass it the `TaskExecutionObserver`s.
2. Supported restrictions are those of [analysis 02, section 5](../analysis/02-api-requirements-mapping.md); an unsupported key is refused at registration. `tenantId` and `withoutTenantId` are accepted and ignored in the matching (D27). Both together are refused by the base class.
3. Refuse an `EXTERNAL` subscription without `taskDescriptionKey` (D8).
4. Refuse an `EXTERNAL` subscription for a type listed in `user-tasks.job-types` (D8).
5. Write `ConcurrentSubscriptionRepository`, and send changes of the stream's subscriptions one after another (D8).
6. Tell the delivery about added and removed subscriptions.

**Tests**

- Unit: each supported key is accepted; an unknown key is refused; a subscription restricted to a tenant receives a task as one without the restriction.
- Unit: a subscription without a job type is refused.
- Unit: subscriptions are added and removed from several threads while tasks are matched, without an error or a lost subscription.
- Unit: an observer is told of a delivery and of its end.

**Notes of 2026-12-29** (decided by the Implementor)

- *`TaskType.USER` is refused* with `UnsupportedOperationException`, "not delivered yet". Registering it would leave an application waiting for tasks that never come.
  S6.1.1 opens it.
- *The deliveries hear of a change through `TaskSubscriptionListener`*, which says only that something changed. What counts is in the repository, so two changes at the
  same moment cannot be applied in the wrong order. "One after another" is the matter of S4.1.2, where the stream is.
- *Refused as well, by the call:* a blank job type, and a `workerLockDurationInMilliseconds` that is no positive number. A lock longer than a year is lowered to one,
  because the end of the lock has to be a date.
- That a subscription restricted to a tenant receives a task like any other is tested in S4.1.3, where restrictions are matched.

**Evidence.** `ZenBpmTaskSubscriptionApiImplTest` (32 tests), `ConcurrentSubscriptionRepositoryTest` (3). Eleven mutants, all killed: the plain list; a blank type, a type
of user tasks and a user task accepted; the lock duration not checked, zero accepted, not lowered; restrictions and payload description not copied; the deliveries not told
of an end; the observers not passed on.

### S4.1.2 Delivery from the stream

- [x] **Depends on:** S4.1.1, S3.2.1.

**Instructions**

1. Implement `SubscribingServiceTaskDelivery`: one stream subscription per distinct job type, with the lock time of the configuration or the longest `workerLockDurationInMilliseconds` among its subscriptions, and the active-job cap.
2. Set up the three pools of D39 and `OpenDeliveries` (D40).
3. Give a job of element type `USER_TASK` without a listener event type to no handler (D8).
4. On a pushed job: build `TaskInformation`, filter the payload by `payloadDescription` (D16), activate the subscription for the task, call the handler with reason `create`.
5. When the handler throws: fail the job with one retry less, naming the client id and the delivery token (D15), deactivate, call the termination handler with `delete`.
6. Unsubscribe a job type when its last subscription is removed.

**Tests**

- A handler receives a task with the whole payload, with a named subset, and with none.
- A throwing handler leads to a second delivery after the backoff when the model allows two attempts, well before the lock would have lapsed.
- The backoff policy of the model is followed when no property sets one.
- After `unsubscribe` no task is delivered.
- A task of a multi-instance element is delivered with its item and its mapped input, and without another variable of the process. This measures G30.

**Note from the reviews of E02, 2026-12-29.** A job whose variables the `VariablesConverter` cannot read never reaches the listener: the
stream logs it (`PROCESS-ENGINE-ZENBPM-007`), and the job comes again each time its lock lapses, without spending a retry. The client's own
converter reads a text of any length; a mapper of the application's has its limits. Decide here whether such a job is failed instead.

**Notes of 2026-12-29** (decided by the Implementor)

- *Variables nobody can read* fail the job, like a handler that throws, and only after a subscription accepted it. `WaitingJobRef.inputVariables` is therefore read when it is
  first asked for, on the thread of the handler. That also takes the reading off the thread of gRPC. Decision 15.
- *Two of the three pools of D39 are built:* the handlers' and, from E03, the commands'. The keeper's comes with S4.3.1. Failures, hand-backs and termination handlers the delivery causes
  itself run on a virtual thread each, so that an engine that is away holds no handler thread.
- *What of D40 is built here:* `OpenDelivery` with its one atomic end, and the adoption of repeats, because every later story stands on both. The rest follows in S4.2.1 to S4.3.2.
- *A task that could not be failed* (the engine was away for longer than the retry time) ends for the application all the same. Nobody works on it any more, and it
  comes again with the same attempt, which must not be taken for a repeat.
- *After a change of the lock time* the lock of a new job is counted with the shorter one for ten seconds: a job does not say which it was locked with.
- *The stop* has the order of D30 already, as `close()`; decision 30 is entered for that. E07 binds it.
- *`deliveryToken` is `null`* only from an engine that is being upgraded. Such a delivery works; its failure names the client id alone, so a repeated failure
  can count twice. What it means for the lock is the matter of S4.3.1.

**Evidence.** `SubscribingServiceTaskDeliveryTest` (31 tests, the client mocked: what an engine does not do when a test wants it to), `OpenDeliveryTest` (3),
`ServiceTaskDeliveryIT` (8, on the engine), `ZenBpmJobStreamTest` (variables read on demand), `EngineCommandsTest` (a call about a job ends with its lock). Gap 17, 24 and 30 are measured. 32
mutants: 30 killed at once; the guard of the shift in the pause was killed after a test for attempt 74 was added; clearing the queue at the stop was superfluous and is gone.

### S4.1.3 Enrichment and restriction matching

- [x] **Depends on:** S4.1.2.

**Instructions**

1. Implement `JobEnricher`: read and cache the instance of a job; walk to the owning instance (D12); read the job for the element instance key only when asked (D11). Repeat a read that does not find a fresh instance (G23).
2. Match restrictions after enrichment. Fail an unmatched job back with unchanged retries, the client id, the delivery token and the growing pause of D10. Warn once per job type.
3. Fill the meta of [analysis 02, section 8](../analysis/02-api-requirements-mapping.md).

**Tests**

- Two subscriptions for one job type, restricted to different processes, each receive only their own tasks.
- A task with no matching subscription is delivered later to a subscription that is added afterwards, within the longest pause.
- Unit: the pause is one second up to the tenth attempt, then doubles to the maximum.
- Two adapters with different restrictions on one job type: every task reaches the right one. Record the time and the attempts.
- Five hundred unmatched tasks: the number of returns per minute falls, and a new task of the type is delivered within two seconds.
- A task inside an embedded sub-process carries the `processInstanceId` returned at start. This measures G13.
- A task inside a called process carries the called instance's id.
- The instance is read once for ten tasks of the same instance.

**Notes of 2026-12-29** (decided by the Implementor)

- *When the instance cannot be read or is not there,* the job goes back like an unmatched one, with a warning of its own (`PROCESS-ENGINE-ZENBPM-115`). No attempt begins later than five
  seconds after the first, and not thirty as for a command. Decision 11.
- *An unknown type of a row ends the walk.* Decision 12.
- *The element is compared before anything is read,* so a job of somebody else's element costs no read.
- *The subscriptions are looked up again after the reads,* since one may have ended meanwhile.
- *New gap 33:* each hand-back moves the model's `retryBackoff` list one step on. Decision 10 names it as part of the price.
- *The pause has a part that is left to chance* (between one and two seconds up to the tenth attempt, then doubling, and always the upper half of it). With the exact second of the plan the test
  with two applications failed in two of five runs: the engine serves its clients strictly in turns, and jobs that come back in step can go to the wrong one again and again. Decision 10.
  *Changed on 2026-12-30, after the test failed in the CI:* any second from none to that maximum. The upper half differed too little for one job to overtake another, and in about one run of fifty a
  task had not arrived after a minute.
- `JobEnricher` is public and can be handed to a second delivery, so that E06 shares what it remembers.

**Evidence.** `JobEnricherTest` (10 tests), `SubscribingServiceTaskDeliveryTest` (4 more: read once for ten tasks), `ServiceTaskMatchingIT` (9, on the engine). Gaps 12, 13 and 33 are measured, and 2 for
subscriptions. Measured: with two applications twenty tasks reached the right one within 6.5 seconds, after four returns at most; 500 tasks nobody accepts came back 5,800 times in twenty
seconds and 1,050 times in the next twenty, and a new task arrived after 0.1 seconds. 20 mutants, all killed; one of them only after a test was added for threads that wait for a read
that fails.

## F4.2 Completion

### S4.2.1 Complete with payload

- [x] **Depends on:** S4.1.3.

**Instructions**

1. Implement `completeTask`: complete the job with the payload in one call (D13), close the delivery in `OpenDeliveries`, deactivate the subscription, call the termination handler with `complete`.
2. Complete the future when the engine has answered. A job that is gone fails the future and terminates the task with `delete`.

**Tests**

- For a model with output mappings, the mapped variables are in the instance after completion, and no other name of the payload is.
- For a task in a sub-process, a mapped variable reaches the owning instance only where an output mapping of the sub-process names it as well.
- For a model without output mappings, the completion succeeds and no name of the payload is in the instance; the job's `outputVariables` hold the payload. This measures G4.
- One request reaches the engine per completion.
- Completing twice succeeds twice, and the instance moves on once.
- Completing a task whose instance was cancelled fails the future and terminates the task with `delete`.
- An integer above 2^53 in the payload comes back rounded. This measures G21.

**Note from E03, 2026-12-29.** A completion runs through `EngineCommands.execute`, as every command does. Its `prepare` holds what is wrong with the
command and is thrown by the call; what the engine answers fails the future (decision 41). `EngineCalls.call` has no parameter for the end of a lock yet: add
`lockEnd` and pass it on to `ZenBpmCommandRetry.call`. The handler pool must not be the executor of `EngineCommands` (decision 39).

**Notes of 2026-12-30** (decided by the Implementor)

- *The reason of a termination* is `complete` for what the application asked for and the engine accepted, and `delete` for everything else. Decision 40.
- *The order:* the engine's answer, the termination handler, the future. A termination handler that throws is only logged.
- *After an answer `500` the job is read,* since the engine gives it also when the command was carried out. Decision 40.
- *A command that is under way decides about the task,* so a handler that throws beside it fails the task only when the command did not end it. For that `EngineCommands.execute` tells when
  a command will never run (`notBegun`).
- *A completion of more than 4 MiB* is refused by the engine before anything happened: the job stays active, and the task open. Gap 21.

**Evidence.** `ZenBpmServiceTaskCompletionApiImplTest` (19 tests, the client mocked), `ServiceTaskCompletionIT` (8, on the engine), `EngineCommandsTest` (one more). Gaps 4 and 21 are
measured. 17 mutants: 16 killed at once, and one, with two
commands under way, after a test was added for it.

### S4.2.2 BPMN error

- [x] **Depends on:** S4.2.1.

**Instructions**

1. Implement `completeTaskByError` as D14 says, with the client id and the delivery token (D15), then release, deactivate and terminate as in S4.2.1.

**Tests**

- The instance leaves by the error boundary event that catches the code, and the payload reaches it.
- A code nothing catches raises an incident.

**Notes of 2026-12-30** (decided by the Implementor)

- *The variables of an error* reach the process through the output mapping of the event, or all of them when it has none. The opposite of a completion; decision 14, and a note for the
  reference page in S11.1.1.
- *A blank error code is refused by the call.* The engine would take it for a failure without a code.
- *After an answer `500`* the job tells whether the error was taken (gap 25). The future fails, and the task ends with `complete`. (Changed with the reviews: the job alone does not tell it.)
- *The demo of milestone M2* is `ServiceTaskProcessIT`. It uses the interfaces of the API alone.

**Evidence.** `ServiceTaskFailureIT` (5 tests, on the engine), `ServiceTaskProcessIT` (1), `ZenBpmServiceTaskCompletionApiImplTest` (8 more). Gap 25 is measured for the BPMN error. 6 mutants, all killed.

### S4.2.3 Fail and retry

- [x] **Depends on:** S4.2.1.

**Instructions**

1. Implement `failTask` as D15 says: retries from the command, else none, so that the engine counts; a backoff only when the command or the property sets one, rounded up to whole seconds; the client id and the delivery token; `errorDetails` appended to the reason.

**Tests**

- A failed task with retries left is delivered again after the backoff, with `retries` one lower in its meta.
- A failed task with no retries left raises an incident.
- `retryCount` and `retryBackoff` of the command override the defaults.
- A failure of a superseded delivery fails its future and leaves the current delivery open (D40).
- A model without `retries` raises an incident at the first failure. This measures G14.

**Notes of 2026-12-30** (decided by the Implementor)

- *The task ends with `complete`,* since it was failed as the application asked. A handler that throws ends it with `delete`, as before.
- *A `409` is looked into:* only a job that has ended ends the task. Decision 15.
- *A failure that a repeat overtakes* is sent again with the token of the repeat, as the delivery does it for a handler that throws.
- *The pause of the property* reaches `failTask` through a constructor parameter of `ZenBpmServiceTaskCompletionApiImpl`. E07 has to hand it to both the delivery and the completion.
- *Without an open delivery* a failure cannot be repeated when its answer is lost (`OutcomeUnknown`). It is in the KDoc.

**Evidence.** `ServiceTaskFailureIT` (5 more tests, on the engine), `ZenBpmServiceTaskCompletionApiImplTest` (11 more), `OpenDeliveryTest` (one more). Gap 14 is measured. 13 mutants: 11 killed at once,
and two after tests were added: a completion that is under way when the next attempt comes, and a command that is refused before it began.

## F4.3 Locks

### S4.3.1 Lock keeper

- [x] **Depends on:** S2.2.3, S4.2.1.

**Instructions**

1. Implement `JobLockKeeper` on threads of its own (D39): from receipt, extend each open job's lock at half its lock time, with its delivery token; stop on completion, failure or error; stop after `service-tasks.max-lock-time` and then terminate the task with `delete` (D9).
2. In each round read the job; when it is no longer active, stop and terminate the task with `delete` (D9).
3. Connect it to the commands of F4.2: each of them releases the keeper.
4. Raise and lower the cap of a type by its tasks that are open after their handler returned (D42).
5. Offer a stop of all extensions, for the lifecycle binding of S7.2.1.

**Tests**

- A task completed after three lock times is accepted and was delivered once.
- A task never completed is terminated with `delete` after the maximum and is then delivered again.
- With a cap of two and two handlers that still run, a third task is not delivered until one of them returns. This measures G16.
- With a cap of two and four tasks whose handlers returned without completing them, a fifth task is delivered at once, and all five complete.
- With as many tasks past the lock maximum as the cap, a new task of the type is still delivered.
- Cancelling the instance of an open task terminates the task within half a lock time.
- Four handler threads and twelve tasks whose handlers wait for their own completion with `.get()`: all twelve complete.
- With every handler thread blocked for three lock times, no task is delivered twice.

**Notes of 2026-12-30** (decided by the Implementor)

- *Completed by somebody else* ends the task with `complete` and not with `delete`, as decision 17 plans it for user tasks. Decision 9.
- *The job is read before the extension,* so that a job that has ended is not locked for longer.
- *A virtual thread for each round* and one timer thread, instead of the small fixed pool of the plan. Decision 39.
- *A task whose lock the engine still counts* keeps the cap up until the lock has lapsed. Decision 42.
- *A subscription that asks for a longer lock than the maximum* gets it: the maximum is then its lock time.
- *A delivery without a token* ends with its lock.
- *The stop* of all extensions is part of `SubscribingServiceTaskDelivery.close()`, after the handlers and before the stream.

**Evidence.** `JobLockKeeperTest` (27 tests, the client mocked), `ServiceTaskLockIT` (9, on the engine), `OpenDeliveryTest` (two more), `SubscribingServiceTaskDeliveryTest` (one more). Gap 16 is
measured, and gap 26 for the adapter. Measured: with a cap of two and four open tasks the fifth arrived after 0.1 seconds; a cancelled instance was noticed after one second with a lock of
two, and with a cap of one the next task arrived 0.1 seconds after that. 39 mutants: 34 killed at once, and
five after tests were added or sharpened: a maximum that waits for the next round, a plan for a delivery that has ended, a change of the cap for each task, a warning that comes twice, and the slot of a job somebody
else ended.

### S4.3.2 Lost locks and repeats

- [x] **Depends on:** S4.3.1.

**Instructions**

1. When a job is pushed again while this application instance holds it open: with the same `attempt`, take over the new token and lock and do not call the handler; otherwise terminate the first delivery with `delete` and deliver again (D40).
2. When an extension answers that the lock is lost, terminate that delivery with `delete` and stop extending.
3. A completion for a task whose lock was lost is still sent; the engine accepts it if the job is still active.

**Tests**

- After an engine container of the test's own restarts behind the relay (S1.2.1) while a task is open, the handler is not called again, the lock is extended with the new token, and the completion succeeds.
- With a second application instance: when the stream of the first one ends, the task is delivered to the second at once. This measures G15.
- The late completion of the first delivery succeeds if it arrives before the second one's.
- A late answer to a command of the first delivery does not end the second.

**Notes of 2026-12-30** (decided by the Implementor)

- *A lost lock does not end the task at once,* as instruction 2 says. The end of the stream takes the lock as well, and then the repeat is still to come. The delivery stays open for it while the
  stream is away and five seconds longer. Decision 40.
- *A task that went to another instance* therefore ends for the first one about five seconds after its stream is back, with `delete`, or with `complete` when the other one has completed it by then.
- *The number of the attempt* starts again after an incident was resolved. Decision 40 names the limit.

**Evidence.** `ServiceTaskRepeatIT` (3 tests, on the engine; one restarts an engine of its own behind two relays, and gives the commands their engine back before the stream, so that an extension is refused before the
repeat), `JobLockKeeperTest` (4 more), and from the stories before `ZenBpmServiceTaskCompletionApiImplTest` ("the next attempt overtakes the answer to a failure, and is left alone by it") for the late
answer. Gap 15 is measured for the adapter. 12 mutants, all killed.

## Answers to the reviews of E04, 2026-12-30

Three reviews of the head `bf481c8`, no Blocker. Twenty findings, all valid; one is answered with a limit in the decisions, and one in part.

Around the end of a task:

- *A repeat that arrived while the lock keeper read the job for the last time was ended with `delete`.* The keeper ends a lost delivery only while its token is still the lost one (`JobLockKeeperTest`).
- *A failure refused a moment before its repeat arrived was not sent again,* as decision 40 promises. It is, as soon as the repeat is there.
- *When the next attempt overtook the answer to a failure, the reason was a guess,* and the future could be done before the termination handler. Now the answer decides, for every command that is under
  way, and the next handler waits for it. The same holds for a completion that is sent while the failure of the handler is under way; that task ended with `delete` although the completion was accepted.
- *A delivery that ended before its handler was called let the next one overtake the end of the one before.* It is kept until that end is over.
- *A `500` and a job that has ended do not prove that the error ended it.* With the instance cancelled and a payload of 5 MiB the task ended with `complete`. The failure is sent once more, and the
  engine tells by its token whether it knows it. Decision 14.
- *After such a `500` the engine kept the lock, and the cap did not count it.* That second call frees it; where it does not, and for a completion, the cap counts the lock. Decision 42. With a cap of one and a lock of twenty
  seconds the next task arrived after 0.2 seconds; a reviewer had measured 20.

Around the start of a handler and the stop:

- *Reading the only subscription could fail while it was removed.* Kotlin's `toList` copies a list of one in two steps. The repository copies in one.
- *A handler could be called after its subscription or the delivery had ended,* when its variables took long to read. Both are looked at again after that. Decision 30.
- *An `Error` before the handler was called left the job locked for an hour.* It is caught like an exception.
- *A job without retries became an incident when nobody accepted it.* It goes back with one. Decision 10.
- *The end of the delivery did not forget the open tasks,* as decision 30 says. It does, except that a late command still names its delivery.
- *A lock time or a grace beyond the range of a date* made every job fail. More than a year is refused.

Texts and tests:

- *Messages:* unreadable variables have one of their own (`131`), the stop warns only of handlers that run, and a refused failure does not claim that the job is active when nobody could read it.
- *Two engine tests did not fail without the counted slots, and the one of the outage not without an extension.* They measure the time with longer locks now, and compare the delivery tokens.
- *An unsubscription alone keeps the locks* has an engine test, and decisions 16 and 30 name theirs. Gap 33 named the wrong function.
- *"Five seconds at most"* is the time in which another attempt may begin. Decisions 11 and 40 say so. A budget over all reads of a job was not built: only an engine that takes the call and does not answer
  makes the difference, and the wait is limited by the request timeout.
- *A read of the job that hangs delays the extension of its lock.* Left as it is: decision 9 says that a lock should last several times the request timeout.

Not followed: that a handler be admitted in one step with the end of its subscription. The look is made right before the call, and a thread that pauses between the two cannot be told from one that pauses at the first line of the
handler.

29 mutants of the fixes: 28 killed, two of them after tests were added. The last one showed a check that changed nothing, and it was removed.

`TZ=Etc/UTC ./mvnw clean verify` on JDK 21 (eight projects): green, 268 unit tests and 81 engine tests in `zenbpm-core`, 221 and 64 in
`zenbpm-client`, 28 and 8 in `zenbpm-test-container`, 77 in `adapter-testing`, none skipped.
