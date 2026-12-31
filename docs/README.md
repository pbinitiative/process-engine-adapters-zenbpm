# Planning documents

These documents plan an adapter from the bpm-crafters Process Engine API to ZenBPM. They were written on
2026-12-13, before any code. What is implemented since then is ticked off in the [roadmap](plan/00-roadmap.md)'s epics; the
rest of the architecture is a plan. On 2026-12-28 they were revised for the engine
branch that carries the engine changes this plan asked for, and corrected after independent reviews and
trials against that engine. On 2026-12-29 the pin moved to the commit that carries the fifth change. Passages changed by the review say so.

## Reading order

| # | Document | Answers |
|---|---|---|
| 1 | [analysis/01-zenbpm-capabilities.md](analysis/01-zenbpm-capabilities.md) | What can the engine do, and through which calls? |
| 2 | [analysis/02-api-requirements-mapping.md](analysis/02-api-requirements-mapping.md) | What does the Process Engine API promise, and how much of it does the engine carry? |
| 3 | [analysis/03-reference-adapters-assessment.md](analysis/03-reference-adapters-assessment.md) | What is taken from the Camunda 8 adapter, and what from the VanillaBP adapter? |
| 4 | [architecture/01-architecture.md](architecture/01-architecture.md) | Which modules and classes, and how do they work together at run time? |
| 5 | [architecture/02-design-decisions.md](architecture/02-design-decisions.md) | Which decisions shape the design, and why? |
| 6 | [architecture/03-deviations-and-gaps.md](architecture/03-deviations-and-gaps.md) | Where does the adapter behave differently from the API's promise, and which engine change would close each gap? |
| 7 | [plan/00-roadmap.md](plan/00-roadmap.md) | In which order is it built, and what proves each step? |
| 8 | [open-questions.md](open-questions.md) | What must the ZenBPM maintainers and the adapter owners answer? |

Three pages are no plan and speak to whoever uses the adapter: [quickstart-zenbpm.md](quickstart-zenbpm.md) builds a first application, [reference-zenbpm.md](reference-zenbpm.md) says what the adapter does and where ZenBPM differs, and [testing-zenbpm.md](testing-zenbpm.md) how to test a
process and an application. They have the shape of the pages of the other adapters. `PagesConventionTest` holds them to the code: their properties, settings, calls, gaps, links, the tests they name, and the files of the quickstart.

[releasing.md](releasing.md) is for the maintainers: how a version is released, and what has to be done before the first one.

## Who owns what

| Document | Becomes | Owner |
|---|---|---|
| `architecture/02-design-decisions.md` | `DECISIONS.md` in the repository root, entry by entry, when the first story relies on an entry | adapter owners |
| `architecture/03-deviations-and-gaps.md` | `GAPS.md` in the repository root, and the section "Deviations" of [reference-zenbpm.md](reference-zenbpm.md), where its draft of that section went | adapter owners |
| `plan/` | stays where it is; stories are ticked off as they are merged | adapter owners |
| `plan/epic-12-engine-enablement.md` | issues and pull requests in `pbinitiative/zenbpm` | ZenBPM maintainers |
| `open-questions.md` | stays; answers are appended with a date, never rewritten | both |

## Rules these documents follow

- A statement about the engine names the source file it was read from. Paths that start with `zenbpm/` are
  relative to the engine repository at the pinned commit.
- A statement about the Process Engine API names the class. Paths that start with `process-engine-api/`,
  `process-engine-api-testing/` or `process-engine-adapters-camunda-8/` are relative to the bpm-crafters
  repositories.
- A statement taken from the VanillaBP adapter names its decision or gap number there, written as
  "VanillaBP adapter decision 12" or "VanillaBP adapter GAPS 30".
- What could not be settled from the source is an open question, not a statement.
- Decisions and gaps are numbered once. A number is never reused. A decision that is replaced stays, with a note
  that names its successor.

## The engine the plan is written against

| | |
|---|---|
| Branch | `feature/process-engine-api-enablement` of `pbinitiative/zenbpm` |
| Commit | `a1c174fe0ba20c19ae63fa77334af8fe79d8f7a2` (2026-12-28) |
| Release | none contains it yet; the engine reports the version `v1.11.0` all the same |
| Image | none is published; it is built from the commit (decision 6) |

Until 2026-12-28 the plan was written against v1.11.0, commit `b04e7d0fa7f152325dfa26d0525547333e529540`. Statements
that name `b04e7d0f` were read there. Between the two commits lie five pull requests, made for this adapter and
merged into the branch, and 14 commits of `main` that change documentation, dependencies and the moment the
stream sends its headers.

| Pull request | What it brings | Question | Gap |
|---|---|---|---|
| [#1006](https://github.com/pbinitiative/zenbpm/pull/1006) | the answer to a publication names the process instance, and whether it was started or reached | 1 | G5 |
| [#1007](https://github.com/pbinitiative/zenbpm/pull/1007) | every start message answered `201` has started an instance | 8 | G8 |
| [#1008](https://github.com/pbinitiative/zenbpm/pull/1008) | a null or empty assignee clears the assignee, documented | 3 | G11, in part |
| [#1009](https://github.com/pbinitiative/zenbpm/pull/1009) | a test-only call that advances the waiting timers | 6 | G20, in part |
| [#1011](https://github.com/pbinitiative/zenbpm/pull/1011) | a decision is answered with its result as it is, also a list or a bare value, and each required decision with its own | 18 | G27 |

The first four were tried on 2026-12-28 with the same requests against a container of v1.11.0 and one of commit
`cb4b5592`, the pin of that day:

| Request | v1.11.0 | `cb4b5592` |
|---|---|---|
| start by message | `201` without a body | `201` with the key and `started` |
| fifty starts of one message name at once | 28 answered `201`, 22 answered `404`, 7 instances | 50 answered `201`, 50 instances, 50 different keys |
| assign with `null` | `400` | `204`, assignee cleared |
| assign with an empty string | `204`, assignee cleared | the same |
| advance by `PT5M` with a five-minute timer waiting | no such call | `200`, the instance has completed when the call returns; `403` without the test mode |

The fifth, #1011, is the only change between `cb4b5592` and the pin, and it touches the evaluation of decisions over
REST and nothing else. What was tried at `cb4b5592` therefore holds at the pin. #1011 itself was tried on 2026-12-29 with
the same requests against a container of each commit:

| Decision | `cb4b5592` | `a1c174fe` |
|---|---|---|
| `FIRST`, one unnamed output | `500` | `42` |
| `FIRST`, several named outputs | `{"discount":20,"reason":"high"}` | the same |
| `FIRST`, no rule matches | `null` | the same |
| `COLLECT`, one named output | `500` | `[{"discount":10},{"discount":2.5}]` |
| `COLLECT`, one unnamed output | `500` | `[10,2.5]` |
| `COLLECT`, no rule matches | `500` | `[]` |
| `COLLECT` with `SUM`, one named output | `{"discount":12.5}` | the same |
| `COLLECT` with `SUM`, one unnamed output | `500` | `3` |
| `RULE ORDER`, one named output | `500` | `[{"discount":20},{"discount":5},{"discount":15}]` |
| literal expression with a string | `500` | the string |
| required decisions over four levels | each with the output of the decision asked for | each with its own |

The VanillaBP adapter stays on its own pin.

## Vocabulary

| Term | Meaning here |
|---|---|
| API | the bpm-crafters Process Engine API, version 1.8 |
| adapter | this project |
| Camunda 8 adapter | `process-engine-adapters-camunda-8`, the model for this project |
| VanillaBP adapter | `zenbpm-vanillabp-adapter`, the sibling that already talks to ZenBPM from the JVM |
| job | ZenBPM's unit of external work: a service task, a user task, a send task or a listener |
| stream | the gRPC `JobStream` call, the only gRPC call the engine offers to clients |
| look | one run of the user-task poller |
| owning instance | the process instance a caller started, as opposed to the rows the engine keeps for its sub-processes |
| contract suites | the six abstract test suites of `process-engine-api-testing-contract` |
| delivery | handing a task to the `TaskHandler` of a subscription |
| termination | telling the `TaskTerminationHandler` of a subscription that a task is gone |

## Status legend of the plan

`[ ]` not started · `[~]` in progress · `[x]` done · `[!]` blocked on an open question
