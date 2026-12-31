# Epic 12: Engine enablement

**Goal.** For each gap that the engine could close, a proposal to the ZenBPM maintainers and the adapter change
that follows once it ships.

**Done when.** Each item below is an issue or a pull request in `pbinitiative/zenbpm`, or is recorded as declined
with the maintainers' reason.

This epic changes the engine, not the adapter. Work in the engine follows `zenbpm/AGENTS.md`. Each item is
filed after the adapter story that measures its gap, so that the proposal carries a test. Several items overlap
with the VanillaBP adapter's engine-enablement list (its `docs/plan/epic-13-engine-enablement.md`); where one
exists there, extend it instead of opening a second.

G*n* points to [../architecture/03-deviations-and-gaps.md](../architecture/03-deviations-and-gaps.md), and from G31 on to
[GAPS.md](../../GAPS.md).

| Item | Proposal | Closes | Value to this adapter | Related item of the VanillaBP adapter |
|---|---|---|---|---|
| E12.1 | *Done, #1006.* `POST /messages` answers with the key of the instance it started or reached | G5 | removes the token variable and the lookup | E13.4 |
| E12.2 | User-task events: created, assigned, completed, terminated, on the stream or as a list ordered by change | G9 | push instead of polling | E13.5 |
| E12.3 | User-task attributes on the job: candidate groups and users, due and follow-up date, priority, form key; calls to change them | G10, G11 | the modification API in full; the assignment meta | none |
| E12.4 | `WaitingJob` and `Job` carry definition key, `bpmnProcessId`, element instance key, business key and owning instance key | G12, G13 | removes the enrichment reads | E13.6, E13.14 |
| E12.5 | An option, per engine or per completion, to propagate completion variables that no mapping names. Not wanted: the rule is intended, and the adapter follows it (answer to question 5); not filed | G4 | none | E13.2 |
| E12.6 | Signal events and a call to broadcast a signal. Not planned in ZenBPM (answer to question 7); not filed | G1 | `SignalApi` | none |
| E12.7 | A strict publication that never falls back to a start event; buffering with a time to live; a message id | G6, G7 | Camunda 8 semantics for correlation | E13.8 |
| E12.8 | *Done, #1009.* A test-only call that advances the waiting timers by a duration, refused unless the engine runs in a test mode (design C of question 6) | G20 | the timer contract suite; fast timer tests | none |
| E12.9 | Tenants | G2 | tenant restrictions | none |
| E12.10 | Authentication and TLS | G3 | secured deployments without a proxy | E13.9 |
| E12.11 | An error of a step behind a start or a message is not the answer to that start or message; the answer names the instance, as a start by definition does | G25 | an application knows whether to repeat | none; its GAPS 29 |
| E12.12 | The lock of a job is dropped when the job is terminated, and an extension is refused | G26 | saves one read per open task and round; frees the slot at once | none; its decision 40 |
| E12.13 | *Done, #1011.* The result of a decision is passed on as it is, also when it is a list or a bare value (question 18) | G27 | `COLLECT` tables | none; its GAPS 34 is about the shape |
| E12.14 | A number is taken as a correlation key by its text. Measured by E05; not filed | G34 | models moved from Camunda 8 run unchanged | none looked up |
| E12.15 | A file whose start message another process holds is refused and not stored, or the message starts an instance of each process. Measured by E05; not filed | G35 | a deployment that fails leaves nothing behind | none looked up |
| E12.16 | A message reaches an event that waits, whatever happened in another branch of the instance. Measured by E05; not filed | G36 | a correlation does not depend on incidents elsewhere | none looked up |
| E12.17 | A user task can be completed whatever happened in another branch of the instance. Measured by E06; not filed | G37 | a person's work is not refused because of a failure elsewhere | none looked up |
| E12.18 | The cluster allots the key and the version of a DMN file once, as it does for a process, and the answer names that key. Measured by E09; not filed | G39 | `deploymentKey` is always one the engine has | none looked up |
| E12.19 | A DMN file is checked as a whole when it is deployed. Measured by E09; not filed | G40 | a mistake is told at the deployment, and the adapter's own check can go | none looked up |
| E12.20 | Decisions that require each other in a circle are refused, or their evaluation fails without ending the engine. Measured by E09; not filed | G41 | no model can end the engine | none looked up |
| E12.21 | A DMN file with a version tag that is deployed again keeps its key and its place, as a process does. Measured by E09; not filed | G18 | two releases of an application do not switch the latest version back and forth | none looked up |
| E12.22 | A date, a time and a duration in the result of a decision are ISO texts. Measured by E09; not filed | G42 | a decision can return a date without a detour in the model | none looked up |
| E12.23 | A decision with a dot in its id is found at its latest version. Measured by E09; not filed | G43 | every id that deploys can be evaluated | none looked up |
| E12.24 | A business knowledge model is evaluated, or a decision that requires one is refused or fails. Measured by E09; not filed | G44 | a model that is not evaluated as drawn is told, and does not look like "no rule matched" | none looked up |
| E12.25 | The text of an error names the variables of an expression and not their values. Measured by E09; not filed | G45 | a failure can be logged | none looked up |

## Done, in a branch

On 2026-12-28 five changes were merged into the engine's branch `feature/process-engine-api-enablement`: E12.1
(#1006), E12.8 (#1009), E12.13 (#1011), and two that had no item here, the fix for lost start messages (#1007, question 8) and the
documented way to clear an assignee (#1008, question 3). What remains is not work of this plan but a condition for
releasing the adapter: the branch has to be merged into the engine's `main` and released (D6). CI runs only for
pull requests to `main`, so the engine's full checks see the five changes there for the first time.

## Order of value

1. **E12.2, E12.3.** Together they turn user tasks from "assignee only, polled" into what task-list applications
   built on this API expect. Neither is supported for now (answers to questions 2 and 4 of 2026-12-28), and
   neither is filed until that changes; the adapter polls meanwhile.
2. **E12.4.** Saves one read per process instance.
3. **E12.7.** Brings the correlation of messages closer to Camunda 8.
4. **E12.12, E12.11.** Small corrections, found by the review of 2026-12-28. **E12.14 to E12.16.** The same, found by E05 on 2026-12-30. **E12.17.** The same, found by E06 on 2026-12-30. **E12.20.** Small as well, and the most urgent of all: one file ends the engine. **E12.18, E12.19, E12.21 to E12.25.** Small corrections, found by E09 on 2026-12-30.
5. **E12.9, E12.10.** Larger engine features with reasons beyond this adapter.

E12.5 is not in this order. The maintainers hold the rule on purpose, and the adapter follows it (question 5,
D13).

E12.6 is not in this order either: signals are not planned in ZenBPM (question 7).

## The adapter change that follows each item

| Item | Adapter change | Decision replaced |
|---|---|---|
| E12.1 | done: the key is read from the answer; the token and the lookup are not built | D24, by D38 |
| E12.2 | a `LISTENER`-like delivery strategy beside `SCHEDULED` | D17 extended |
| E12.3 | implement the modification commands; fill the meta keys | D20, D21 |
| E12.4 | read from the job; keep the cache only for older engines if two are supported | D11, D12 |
| E12.5 | none | none |
| E12.6 | implement `sendSignal`; run the signal scenario | D26 |
| E12.7 | map `messageTTL` and `messageId`; drop the retry window | D25 |
| E12.8 | done: `timePasses` uses the call; `supportsTimeTravel()` is `true`; the timer suite runs | D33 extended |
| E12.9 | pass `tenantId` to the engine instead of ignoring it | D27 |
| E12.10 | credentials in the client | D34 |
| E12.11 | drop the "an instance may exist" text; let the retry window repeat safely | D7, D23, D25, D38 |
| E12.12 | drop the read of the lock keeper | D9 |
| E12.13 | done: lists and bare values are mapped, and S9.1.2 tests them against the engine | D29 extended |
| E12.14 | none | none |
| E12.15 | none, or a better text when the deployment is refused | D28 |
| E12.16 | none | D25 |
| E12.17 | none | D19 |
| E12.18 | none | D28 |
| E12.19 | drop the check of DMN files | D50 |
| E12.20 | drop the check for circles | D50 |
| E12.21 | none; the reference page recommends version tags for decisions too | D28 |
| E12.22 | none | D29 |
| E12.23 | drop the text about the dot | D29 |
| E12.24 | none | D29 |
| E12.25 | drop the warning in the KDoc | D29 |

## Shape of a proposal

Each proposal filed upstream has: the gap as measured (the adapter test and its result), the engine source that
shows why, the proposed API change as a diff of `openapi/api.yaml` or `zenbpm.proto`, the behaviour when the
feature is not used, and the engine test that would prove it.
