# Testing a process on ZenBPM

`process-engine-adapter-zenbpm-testing` runs process tests written with
[process-engine-api-testing](https://github.com/bpm-crafters/process-engine-api-testing) on ZenBPM. The tests name no engine but in the
qualifier `zenbpm`. This page is a first form: it says what is there, and which scenarios of the contract are left out.

## Dependencies

Both with the scope `test`. Nothing is published yet, so this works with a version you built yourself.

```xml
<dependency>
  <groupId>dev.bpm-crafters.process-engine-api-testing</groupId>
  <artifactId>process-engine-api-testing-jgiven</artifactId>
  <version>${process-engine-api-testing.version}</version>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.pbinitiative.zenbpm</groupId>
  <artifactId>process-engine-adapter-zenbpm-testing</artifactId>
  <version>${zenbpm-adapter.version}</version>
  <scope>test</scope>
</dependency>
```

The engine runs in a container, so Docker has to run, and until a release of ZenBPM is pinned its image has to be built once with `bin/build-engine-image.sh`. The [README](../README.md#testing-a-process) shows a first test.

## Settings

They are given as `configuration` of `@UseProcessTestInitializer`, or by a property provider named there. A system property is none.

| Setting | Meaning | Default |
|---|---|---|
| `zenbpm.image` | the image of the engine | the one this version of the adapter is tested against |
| `zenbpm.rest-address`, `zenbpm.grpc-address` | an engine that already runs, as `http://host:port` and `host:port`. Both or neither, and not together with an image | a container |
| `zenbpm.test-mode` | whether that engine runs with `CLUSTER_ENGINE_TEST_MODE=true`, so that a test may move its timers | `false` |
| `zenbpm.timeout` | how long an assertion waits | `PT15S` |
| `zenbpm.poll-interval` | the time between two attempts of an assertion | `PT0.1S` |
| `zenbpm.user-task-job-types` | the job types whose user tasks a handler of the test gets, separated by commas. Queries and assertions find those of every type | `user-task-type` |

A setting that begins with `zenbpm.` and is unknown is refused (`ZenBpmProcessTestSettingsTest`).

## What a test has to know

- **One engine for all tests of the JVM.** Nobody cleans it. When a test ends, the process instances it started are cancelled, with their sub-processes and the processes they called. An instance that a timer or a correlated message started is not, because nobody tells the test of it; for the same reason no assertion finds it by itself (`ZenBpmProcessTestContextIT`).
- **`timePasses` moves the timers and not the time.** Every timer that waits becomes due earlier, on the whole engine: those of other tests too, and those of processes that begin with one. Do not run such tests in parallel. `now()`, the pause before a next attempt and the locks stay, and a timer that is created afterwards waits its full time, so two timers one after the other take two calls. A process that begins with an endless
  cycle starts one more instance at each call for as long as the engine runs ([gap 20](../GAPS.md)).
- **A completion reaches the process only through output mappings** ([gap 4](../GAPS.md)). A task of the model whose result the process uses has to declare them.
- **What the assertions mean**, for example that an element counts as passed when the instance has entered it, and what of a called process they see, stands in [decision 49](../DECISIONS.md).
- **Handlers of user tasks run on the thread of the test**, while it queries or waits in an assertion, and at no other time.
- **Task keys.** An external task is found by its job type, a user task by the id of its element.

## The contract

The adapter runs the compatibility suites of `process-engine-api-testing-contract` in every build. All scenarios pass, but for one:

| Suite | Scenario | On ZenBPM |
|---|---|---|
| `ExternalTaskCompatibilitySuite` | both | pass |
| `UserTaskProcessCompatibilitySuite` | both | pass |
| `UserTaskAssignmentCompatibilitySuite` | both | pass |
| `AlternateStartCompatibilitySuite` | both | pass |
| `TimerCompatibilitySuite` | its only one | passes, on an engine in test mode ([gap 20](../GAPS.md)) |
| `MessageAndSignalCompatibilitySuite` | "adapter correlates a message to the waiting process" | passes, with a model of its own: the suite expects the instance to wait for a signal next, and ZenBPM refuses a model with a signal catch event. A second message stands in its place ([gap 1](../GAPS.md)) |
| | **"adapter delivers a signal to the waiting process"** | **left out.** The engine has no signals ([gap 1](../GAPS.md)) |

CI lists the skipped tests by name in the summary of its job, and fails when any other test is skipped (`bin/list-skipped-tests.py`). `ContractRepetitionIT` runs the suites again on the same engine, with their scenarios in either order.
