# Roadmap

Thirteen epics lead from an empty repository to a released adapter. Each epic file holds its features and
stories. A story is small enough for one pull request and ends with tests that prove it.

D*n* points to [../architecture/02-design-decisions.md](../architecture/02-design-decisions.md), G*n* to
[../architecture/03-deviations-and-gaps.md](../architecture/03-deviations-and-gaps.md).

Status legend: `[ ]` not started · `[~]` in progress · `[x]` done · `[!]` blocked on an open question

## Epics

| Epic | Name | What is true when it is done | File |
|---|---|---|---|
| E01 | Foundation | The repository builds, CI runs, a test starts the pinned engine, and the decision and gap logs exist. | [epic-01-foundation.md](epic-01-foundation.md) |
| E02 | Engine client | Every engine call the adapter needs can be made from Kotlin, and the job stream survives a restart of the engine. | [epic-02-engine-client.md](epic-02-engine-client.md) |
| E03 | Deployment and start | A model is deployed and started through `DeploymentApi` and `StartProcessApi`, by definition and at an element. | [epic-03-deployment-and-start.md](epic-03-deployment-and-start.md) |
| E04 | Service tasks | A subscribed handler receives service tasks and completes them, fails them, or ends them with a BPMN error. | [epic-04-service-tasks.md](epic-04-service-tasks.md) |
| E05 | Messages | A message is correlated, a process is started by message, and a signal is refused. | [epic-05-messages.md](epic-05-messages.md) |
| E06 | User tasks | A subscribed handler learns of user tasks, and they are completed, ended with an error, and reassigned. | [epic-06-user-tasks.md](epic-06-user-tasks.md) |
| E07 | Spring Boot starter | An application gets all APIs by adding one dependency and a few properties, and delivery follows the lifecycle. | [epic-07-spring-boot-starter.md](epic-07-spring-boot-starter.md) |
| E08 | Testing and contract | Engine-neutral process tests run on ZenBPM, and the contract suites pass except for documented exclusions. | [epic-08-testing-and-contract.md](epic-08-testing-and-contract.md) |
| E09 | Decisions | DMN resources are deployed and decisions evaluated through the API. | [epic-09-decisions.md](epic-09-decisions.md) |
| E10 | Examples | The example application of the Camunda 8 adapter runs on ZenBPM. | [epic-10-examples.md](epic-10-examples.md) |
| E11 | Documentation and release | The reference, quickstart and testing pages exist, and a release is on Maven Central. | [epic-11-documentation-and-release.md](epic-11-documentation-and-release.md) |
| E12 | Engine enablement | The engine changes that would close the gaps are proposed upstream, each with the adapter change that follows. | [epic-12-engine-enablement.md](epic-12-engine-enablement.md) |
| E13 | Quarkus | A Quarkus application can use the adapter. Optional, after the first release. | [epic-13-quarkus.md](epic-13-quarkus.md) |

## Milestones

| Milestone | Epics | Demo |
|---|---|---|
| M1 It reaches the engine | E01, E02 | A test starts the engine, deploys a model through the client, opens the stream and receives a job. |
| M2 A process runs | E03, E04 | A process with two service tasks is deployed and started through the API; handlers complete the first task and end the second with a BPMN error that a boundary event catches. |
| M3 Messages and people | E05, E06 | A process waits for a message, is correlated, reaches a user task; the task is delivered, reassigned and completed. |
| M4 Drop-in starter | E07, E10 | The example application starts with the starter on the classpath and a ZenBPM container, and its HTTP requests drive a process to its end. |
| M5 Contract proven | E08 | The contract suites run in CI; the report lists what passes and what is excluded, with the gap for each exclusion. |
| M6 It ships | E09, E11 | A release is on Maven Central with a BOM, and the documentation pages are published. |

E12 runs beside all of them: each proposal can be filed as soon as the gap it closes has been measured by a
story. E13 starts after M6. E12.1, E12.8 and E12.13 are done in the engine's branch that this plan is pinned to; M6 waits
for an engine release that contains it (D6).

*M6 on 2026-12-31:* the pages are there and the release is rehearsed. What is missing for it is a matter of people, the engine release first: [Before the first release](../releasing.md#before-the-first-release).

## Dependencies

```
E01 ──> E02 ──> E03 ──┬──> E04 ──> E06 ──┬──> E07 ──┬──> E09 ──┐
                      │     │            │          │          │
                      │     v            │          └──> E10 ──┼──> E11
                      └──> E05 ──────────┤                ^    │
                                         │                │    │
                                         └──> E08 ────────┴────┘

E12: after the story that measures each gap.     E13: after E11.
```

E08 needs the APIs of E03 to E06. E10 needs the testing module of E08 for its scenario tests. In E05 only one test
of S5.2.2 needs E04. In E09 only the bean needs the starter; S9.1.1 can start after S3.1.1.

## Global story order

One line per story, in the order they are best built. "Proven by" names the smallest observable result.

| # | Story | Epic | Proven by |
|---|---|---|---|
| 1 | S1.1.1 Root build and modules | E01 | `./mvnw verify` succeeds on an empty module tree |
| 2 | S1.1.2 Conventions, licence headers, `AGENTS.md` | E01 | the build fails on a file without a header |
| 3 | S1.1.3 CI | E01 | a pull request runs the build on JDK 21 (until 2026-12-29 on 17 as well) |
| 4 | S1.2.1 Engine pin and container | E01 | a test reads the pinned commit from `/system/status` of the image built from it |
| 5 | S1.2.2 Contract copies | E01 | the check script fails on an edited copy |
| 6 | S1.3.1 `DECISIONS.md` and `GAPS.md` | E01 | both files exist with the entries stories 1 to 5 rely on |
| 7 | S2.1.1 DTOs and JSON | E02 | answers recorded from the engine parse into the DTOs |
| 8 | S2.1.2 REST calls | E02 | each call runs against the engine |
| 9 | S2.1.3 Error classification and retry | E02 | each class of the table is produced by a real engine answer |
| 10 | S2.2.1 Stream: subscribe and receive | E02 | a job of a subscribed type arrives |
| 11 | S2.2.2 Stream: reconnect | E02 | jobs arrive again after the engine container restarts |
| 12 | S2.2.3 Lock extension | E02 | an extended job is not pushed to a second client |
| 13 | S3.1.1 Deploy BPMN | E03 | a deployed model is listed by the engine |
| 14 | S3.2.1 Start by definition | E03 | the returned instance id is found in the engine |
| 15 | S3.2.2 Start at an element | E03 | the history of the instance begins at that element |
| 16 | S4.1.1 Subscription API | E04 | an unsupported restriction is refused at registration |
| 17 | S4.1.2 Delivery from the stream | E04 | a handler receives a task with its payload |
| 18 | S4.1.3 Enrichment and matching | E04 | a subscription restricted to one process does not receive another's task |
| 19 | S4.2.1 Complete with payload | E04 | what the task's output mappings name is in the instance after completion |
| 20 | S4.2.2 BPMN error | E04 | the instance leaves by its error boundary event |
| 21 | S4.2.3 Fail and retry | E04 | the task is delivered again after the backoff |
| 22 | S4.3.1 Lock keeper | E04 | a task completed after three lock times is accepted and was not delivered twice |
| 23 | S4.3.2 Lost locks and repeats | E04 | a repeat to the same application instance does not call the handler again; another instance receives the task |
| 24 | S5.1.1 Correlate | E05 | a waiting instance moves on |
| 25 | S5.1.2 Nothing waits | E05 | the future fails; with a retry window it succeeds once the instance waits |
| 26 | S5.2.1 Start by message | E05 | an instance exists after the call |
| 27 | S5.2.2 Return the started instance | E05 | the returned id equals the instance's key, also under parallel starts |
| 28 | S5.3.1 Signal refusal | E05 | `sendSignal` fails with the documented exception |
| 29 | S6.1.1 Poller | E06 | a user task is delivered once, with reason `create` |
| 30 | S6.1.2 Termination | E06 | a cancelled instance's task is terminated with `delete`, one completed elsewhere with `complete` |
| 31 | S6.2.1 Complete | E06 | the instance moves on with what the task's output mappings name |
| 32 | S6.2.2 BPMN error | E06 | the instance leaves by the task's error boundary event |
| 33 | S6.3.1 Assignment | E06 | the task is delivered again with reason `assign` and the new assignee |
| 34 | S6.3.2 Payload | E06 | the updated variable is in the next delivery |
| 35 | S6.3.3 Unsupported modifications | E06 | each unsupported command throws, and a composite with one of them changes nothing |
| 36 | S7.1.1 Properties and conditions | E07 | the context fails to start without the required properties |
| 37 | S7.1.2 Auto-configuration | E07 | every API bean of E03 to E06 is present |
| 38 | S7.2.1 Lifecycle bindings | E07 | nothing is delivered before `RUNNING`; at `STOPPING` running handlers finish before the stream closes |
| 39 | S7.2.2 Startup check and health | E07 | the log names the engine's commit; health is down when the engine is |
| 40 | S8.1.1 Test initializer | E08 | `@UseProcessTestInitializer(qualifier = "zenbpm")` starts a context |
| 41 | S8.1.2 Query and assert APIs | E08 | each assertion holds and fails as expected on a known instance |
| 42 | S8.2.1 Contract: external task, user task, assignment | E08 | three suites pass, in either order and twice on one engine |
| 43 | S8.2.2 Contract: alternate starts, message and signal, timer | E08 | the report shows passes and named exclusions |
| 44 | S9.1.1 Deploy DMN | E09 | a deployed decision is listed |
| 45 | S9.1.2 Evaluate | E09 | the result of a known table is returned |
| 46 | S10.1.1 Port the example | E10 | the scenario tests pass |
| 47 | S10.1.2 Compose file and requests | E10 | the README's steps work on a clean machine |
| 48 | S10.1.3 `process-engine-worker` | E10 | an annotated worker completes a task |
| 49 | S11.1.1 Reference page | E11 | every property and deviation is on the page |
| 50 | S11.1.2 Quickstart and testing pages | E11 | a new project follows the quickstart to a running process |
| 51 | S11.2.1 BOM | E11 | a consumer builds with the BOM alone |
| 52 | S11.2.2 Release pipeline | E11 | a tagged build is on Maven Central |
| 53 | S11.2.3 Listing | E11 | the three pages are published from this repository, in the shape `process-engine-api-docs` imports |
| 54 | E12.2 to E12.12, without E12.8 | E12 | an issue or pull request upstream for each, or the refusal recorded |
| 55 | S13.1.1 Quarkus extension | E13 | a Quarkus application completes a task |
| 56 | S13.1.2 Native image | E13 | the same in a native image |

## What is deliberately not planned

- Emulating signals, tenants or candidate groups in the adapter.
- A user-task store of the adapter's own.
- Cancelling or migrating instances: the API has no call for them.
- Support for more than one engine release per adapter release.
