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

- [ ] **Depends on:** S4.2.1, S1.2.1.

**Instructions**

1. Implement `ZenBpmProcessTestInitializer` (qualifier `zenbpm`) and register it under `META-INF/services`.
2. Implement `ZenBpmProcessTestContext`: start or reuse the engine container, build the client, the APIs and both deliveries, open the stream; close them in `close()`.
3. `ProcessTestCapabilities`: `supportsTimeTravel()` is `true` for the container; `timePasses` calls `POST /system/v1/timers/advance` (D33). Round the duration up to whole seconds; make no call for zero. A `403` fails the test with a text that names `CLUSTER_ENGINE_TEST_MODE`.
4. Settings from the initializer request: image, poll interval, an address of an engine that already runs, and whether that engine runs in test mode; without that setting `supportsTimeTravel()` is `false` for it.

**Tests**

- A minimal JGiven test with the qualifier deploys, starts and finishes a process with one service task.
- A test against an already running engine works without a container.
- After `timePasses(5 minutes)` an instance that waited for a five-minute timer has moved on, without a wait in the test.
- On an engine without the test mode, `timePasses` fails and names the setting.

### S8.1.2 Query and assert APIs

- [ ] **Depends on:** S8.1.1, S6.1.1.

**Instructions**

1. `ZenBpmQueryApi`: `findUserTasks` and `findExternalTasks` over `GET /jobs`; `getProcessInformation` over the instance.
2. `ZenBpmAssertApi`: waiting element from `activeElementInstances`; passed elements from the history; finished from the state; incidents from the incident list. Every assertion repeats until the polling deadline of the test configuration.
3. `ZenBpmPayloadApi`: process and task payload from the instance's variables.
4. Walk into sub-process rows where an assertion names an element inside one.

**Tests**

- On a process with a known path: each assertion holds where it should and fails where it should.
- `processHasPassedInOrder` fails on the wrong order.

## F8.2 Contract

### S8.2.1 Contract: external task, user task, assignment

- [ ] **Depends on:** S8.1.2, S6.3.2.

**Instructions**

1. Add one runner class per suite, as the Camunda 8 adapter's `C8ExternalTaskCompatibilityTest` and its siblings do.
2. Write the models under `src/test/resources/contract/zenbpm/`, with `zenbpm:` extension elements.
3. Declare output mappings on every task whose completion payload the process uses, as a model for ZenBPM does (D13). Add nothing else to a model that hides a gap.

**Tests**

- `ExternalTaskCompatibilitySuite`, `UserTaskProcessCompatibilitySuite` and `UserTaskAssignmentCompatibilitySuite` pass.

### S8.2.2 Contract: alternate starts, message and signal, timer

- [ ] **Depends on:** S8.2.1, S5.2.2. The answer to question 13 decided that the contract may split.

**Instructions**

1. `AlternateStartCompatibilitySuite`: run both scenarios. Measure whether a start message can be published right after its deployment; if not, add a wait to the testing module's deployment, as the Camunda 8 adapter's ADR 0001 does, and record it as a gap.
2. `MessageAndSignalCompatibilitySuite`: its model continues from the message to a signal catch event, which does not deploy. Run the message scenario with a model whose second wait state is a second message catch event, and say so in the fixture and on the testing page. Disable the signal scenario by overriding it, naming gap 1. Propose upstream to split the suite (question 13).
3. `TimerCompatibilitySuite`: run it unchanged, not in parallel with other tests on the same engine (D33).
4. Write the exclusions into the testing page, each with its gap.

**Tests**

- `AlternateStartCompatibilitySuite` passes.
- The message scenario of `MessageAndSignalCompatibilitySuite` passes; its signal scenario is reported as skipped.
- `TimerCompatibilitySuite` passes.
- The CI report lists the skipped scenario by name.
