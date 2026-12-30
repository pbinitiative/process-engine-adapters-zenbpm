# Epic 08: Testing support and the contract suites

**Goal.** The published module `zenbpm-testing`, with which an application runs engine-neutral process tests on
ZenBPM, and the proof that the adapter meets the contract suites.

**Done when.** `@UseProcessTestInitializer(qualifier = "zenbpm")` runs a JGiven process test against a container,
and the contract suites run in CI with every exclusion named and tied to a gap.

**Contract references.** D33. G1, G10, G20. Questions 6 and 13.
[Analysis 02, section 11](../analysis/02-api-requirements-mapping.md).

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-testing/`.

## F8.1 Testing module

### S8.1.1 Test initializer

- [x] **Depends on:** S1.2.1, S4.3.1, S5.2.2, S6.1.1. The user-task completion and modification APIs join as S6.2.1 and S6.3.2 are done.

**Instructions**

1. Implement `ZenBpmProcessTestInitializer` (qualifier `zenbpm`) and register it under `META-INF/services`.
2. Implement `ZenBpmProcessTestContext`: start or reuse the engine container, build the client, the APIs and both deliveries, open the stream; close them in `close()`. Remember the instances started through the context and cancel those still active in `close()`, so that a scenario leaves no task to the next (D33).
3. `ProcessTestCapabilities`: `supportsTimeTravel()` is `true` for the container; `timePasses` calls `POST /system/v1/timers/advance` (D33). Round the duration up to whole seconds; make no call for zero; refuse a negative one. A `403` fails the test with a text that names `CLUSTER_ENGINE_TEST_MODE`.
4. Settings from the initializer request: image, poll interval, an address of an engine that already runs, and whether that engine runs in test mode; without that setting `supportsTimeTravel()` is `false` for it.

**Tests**

- A minimal JGiven test with the qualifier deploys, starts and finishes a process with one service task.
- A test against an already running engine works without a container.
- After `timePasses(5 minutes)` an instance that waited for a five-minute timer has moved on, without a wait in the test.
- On an engine without the test mode, `timePasses` fails and names the setting.
- After `close()`, no instance the context started is active.

**Note from E07, 2026-12-30.** The testing module depends on the core and not on the starter, so what is in the starter is not there for it: `ZenBpmEngineConnection`, which owns the executor of the commands, and `ScheduledUserTaskDelivery`, the clock of the looks. The first is ten lines to build again:
`EngineCommands(client, ZenBpmCommandRetry(...), executor)` with one virtual thread per command. Instead of the second, call `PullUserTaskDelivery.refresh()`. The order at the end is that of decision 30 and 47: `PullUserTaskDelivery.close()`, `SubscribingServiceTaskDelivery.close()`, which waits for handlers and commands, then the executor, then the client.
`ZenBpmEngineWait` of the client waits for an engine that already runs, and warns when it is not the tested one. Two streams with one client id are refused, so each context needs an id of its own.

**Done, 2026-12-30.** Held by `ZenBpmProcessScenarioIT` (1), `ZenBpmProcessTestContextIT` (15), `TestEngineCallsTest` (14), `ZenBpmProcessTestSettingsTest` (14), `EventuallyTest` (7), `RememberingStartProcessApiTest` (4) and two new tests in `ZenBpmEngineContainerIT`.
Mutants, each seen to fail: the caller gets the future of the start itself; nothing is cancelled; cancelled first; an interrupt kept between the steps of the end; a context that could not be opened is not closed; a duration rounded down; timers moved without asking for the test mode; the last attempt made too early; a zero duration
sent; the failure of an image forgotten. Gap 20 is measured: the pause of a failed job stays where it was when the timers move, and a cycle at the start leaves an instance behind.

**Decided by the Implementor, 2026-12-30**, where the story leaves it open; the reasons are in decisions 33 and 49.

- The settings are `zenbpm.image`, `rest-address`, `grpc-address`, `test-mode`, `timeout`, `poll-interval` and `user-task-job-types`. The timeout and the job types are not in the story. A system property is no setting, although it is one in the Camunda 8 module.
- The engine is waited for when it already runs and also when the image is named, since then it may be another than the tested one.
- To cancel the future of a start gives up the wait and not the start, so that the instance is remembered.
- At the end: user-task delivery, service-task delivery, commands, cancellation, wait for the engine, client. Five seconds for a handler that hangs.
- The timers are moved for the whole engine and not for each instance of the test, although the engine can do the latter: timers that start a process would never fire.
- Every query and every attempt of an assertion looks for user tasks; there is no clock.

### S8.1.2 Query and assert APIs

- [x] **Depends on:** S8.1.1, S6.1.1.

**Instructions**

1. `ZenBpmQueryApi`: `findUserTasks` and `findExternalTasks` over `GET /jobs`, only for instances the context started and the instances those called; `getProcessInformation` over the instance.
2. `ZenBpmAssertApi`: waiting element from `activeElementInstances`; passed elements from the history; finished from the state; incidents from the incident list. Every assertion repeats until the polling deadline of the test configuration. A selection fails when it finds no task and when it finds more than one. Read the history as a whole, every page, and sort it by `createdAt` and then by key: the engine sorts by time only, and a start event and the flow behind it often share a millisecond (tried).
3. `ZenBpmPayloadApi`: `updateProcessPayload`, `getProcessPayload` and `getTaskPayload`; a task's payload follows D20. After a write, read until the change is visible: the contract requires it before the call returns, and the node asked may lag behind (G23).
4. Walk into sub-process rows where an assertion names an element inside one.

**Tests**

- On a process with a known path: each assertion holds where it should and fails where it should.
- `processHasPassedInOrder` fails on the wrong order, and holds on a path longer than one page.
- A selection with two matching tasks fails.

**Note from the reviews of E02, 2026-12-29.** `ZenBpmRestClient.setVariables` can be answered `404` for an instance that was started a
moment ago, and `deleteVariable` with `false` for a variable set a moment ago, when the node asked lags behind (gap 23). On the one node
of the test engine neither was seen.

**Done, 2026-12-30.** Held by `ZenBpmAssertApiIT` (21: each assertion where it holds and where it fails, with its text), `ZenBpmQueryApiIT` (7), `ZenBpmPayloadApiIT` (5), `ZenBpmPayloadApiTest` (2: a node that lags behind), three more scenarios in `ZenBpmProcessScenarioIT` (4), `InstanceReaderTest` (1: the order of what happened in the same millisecond, which no engine gives when a test wants it) and `TaskSnapshotsIT` in the core (3).
Mutants, each seen to fail: no look for user tasks before an attempt, and none before a query; nothing kept of a deleted variable, by the context, by a look and by a command; no walk into sub-process rows, a walk of one level, and one into called processes; the path not sorted, sorted by time alone, and read to its first page only; a failed element taken for a waiting one; the order ignored;
several tasks accepted; restrictions ignored; an instance that has ended waited for; no read after a change of the payload, and no second attempt for an instance that is not known yet; the tasks of others found.

Measured for it: the rows nest as deep as the model does (a sub-process in a multi-instance element in a sub-process has four below its instance, and each is a child of the one above). A multi-instance element is in the history of its outer row once, and once for each iteration in its own. A deleted variable did come back in the payload of a task before the core remembered it.

**Decided by the Implementor, 2026-12-30**, where the story leaves it open; the reasons are in decision 49.

- Assertions look into sub-processes and multi-instance elements and not into called processes, queries for tasks into all.
- An instance the test did not start is answered for when it is named.
- Passed means entered. Incidents that were resolved count. A cancelled instance fails `processIsFinished` at once.
- Restrictions are checked and never ignored. The restrictions to an element are supported for tasks and incidents, and refused where the assertion names its elements.
- `updateProcessPayload` gives up its wait quietly after two seconds.
- The core got two openings: `TaskSnapshots`, one public class for what a task looks like to its handler, whose rules the delivery uses as well, and `OpenUserTasks(keepsAll = true)`.

## F8.2 Contract

### S8.2.1 Contract: external task, user task, assignment

- [x] **Depends on:** S8.1.2, S4.2.2, S6.2.1, S6.3.2.

**Instructions**

1. Add one runner class per suite, as the Camunda 8 adapter's `C8ExternalTaskCompatibilityTest` and its siblings do.
2. Write the models under `src/test/resources/contract/zenbpm/`, with `zenbpm:` extension elements.
3. Declare output mappings on every task whose completion payload the process uses, as a model for ZenBPM does (D13). Add nothing else to a model that hides a gap.

**Tests**

- `ExternalTaskCompatibilitySuite`, `UserTaskProcessCompatibilitySuite` and `UserTaskAssignmentCompatibilitySuite` pass, with their scenarios in either order, and twice in a row on one engine.

**Note from E06, 2026-12-30.** `UserTaskAssignmentCompatibilitySuite` changes the payload of the task and reads it back. That works through `UserTaskModificationApi` and the next look: `refresh()` delivers the task with `update` or `assign`, and a `UserTaskSupport` then has the new payload (`UserTaskProcessIT` in core shows it). A payload that is changed at the
process instance, past the modification API, is not told (gap 9): read it from the instance, or have the testing module call the modification API. An output mapping of the task reads the value from before the change unless the completion has the name (gap 11).

**Done, 2026-12-30.** `ExternalTaskCompatibilityIT` (2), `UserTaskProcessCompatibilityIT` (2) and `UserTaskAssignmentCompatibilityIT` (2) pass. `ContractRepetitionIT` (3) runs them again with JUnit's launcher on the same engine: by the names of the scenarios, backwards, and by name once more. After each run no instance of the contract's processes is active.
Mutant, seen to fail: a context that cancels nothing at its end.

Instruction 3 finds nothing to declare: no suite of this story reads the payload of a completion back from the process. The assignment suite reads back what it changed at the instance and at the task, which needs no mapping. So the models have none.

### S8.2.2 Contract: alternate starts, message and signal, timer

- [ ] **Depends on:** S8.2.1, S3.2.2, S5.2.2. The answer to question 13 decided that the contract may split.

**Instructions**

1. `AlternateStartCompatibilitySuite`: run both scenarios. Measure whether a start message can be published right after its deployment; if not, add a wait to the testing module's deployment, as the Camunda 8 adapter's ADR 0001 does, and record it as a gap.
2. `MessageAndSignalCompatibilitySuite`: its model continues from the message to a signal catch event, which does not deploy. Run the message scenario with a model whose second wait state is a second message catch event, and say so in the fixture and on the testing page. Skip the signal scenario with a JUnit `ExecutionCondition` on the runner that matches the method's name and gives gap 1 as its reason; the suite's test methods are final and cannot be overridden. Propose upstream to split the suite (question 13).
3. `TimerCompatibilitySuite`: run it unchanged, not in parallel with other tests on the same engine (D33).
4. Write the exclusions into the testing page, each with its gap.

**Tests**

- `AlternateStartCompatibilitySuite` passes.
- The message scenario of `MessageAndSignalCompatibilitySuite` passes; its signal scenario is reported as skipped.
- `TimerCompatibilitySuite` passes.
- The CI report lists the skipped scenario by name.

**Note from E05, 2026-12-30.** For instruction 1: a start message sent right behind its deployment was answered `201` thirty times out of thirty, on one node (the
Orchestrator's trial); a cluster was not tried. While a *new version* of a deployed process is being deployed, the message can be answered `404` (decision 38). For
instruction 2: the second wait state needs a message name of its own or the same key as a string, since a correlation key has to be a string (gap 34) and only one process
can begin with a message (gap 35). A model with a signal catch event is refused with `400`, which `SignalModelsIT` of the core shows.
