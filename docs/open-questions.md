# Open questions

Questions 1 to 8, 17 and 18 go to the ZenBPM maintainers, questions 9 to 16 and 19 to the owners of this adapter. Each says
why it matters, what was found, what the plan does until it is answered, and what is recommended. Answers are
appended with a date and never rewritten.

D*n* points to [architecture/02-design-decisions.md](architecture/02-design-decisions.md), G*n* to
[architecture/03-deviations-and-gaps.md](architecture/03-deviations-and-gaps.md), E12.*n* to
[plan/epic-12-engine-enablement.md](plan/epic-12-engine-enablement.md).

## To the ZenBPM maintainers

### 1. Can a publication answer with the instance it started or reached?

**Why it matters.** `StartProcessApi` returns the id of the instance it started, and an application uses that id
to find the instance's tasks later. As long as the engine's answer names no instance, every start by message
costs an extra variable in the process and a search for it, and the search fails where a start event's output
mappings drop the variable. Every application that starts processes by message pays for this.

**Found.** `POST /v1/messages` answers `201` with no body (`zenbpm/openapi/api.yaml`, `publishMessage`). The
Process Engine API returns the instance id of a start by message, and requires it to equal the id later seen on
the instance's tasks.

The start is not asynchronous. The REST handler waits for `PublishMessage` in `zenbpm/internal/cluster/node.go`,
which waits for the partition leader, which runs `handleStartEventInstanceCreation` in
`zenbpm/pkg/bpmn/start_event_instance_creation_handler.go`. That function calls
`CreateInstanceWithStartingElements` and discards the instance it returns. For a correlation, the subscription
names its instance. So the key is known before the answer is sent, and three places do not pass it on: the
engine function, which returns an error only; `PublishMessageResponse` in
`zenbpm/internal/cluster/proto/zen_cluster.proto`; and the REST answer.

**Plan meanwhile.** The adapter adds a token variable and searches the instances created since the publication
(D24).

**Recommendation.** A body with the process instance key, and whether the message started an instance or was
correlated to one. E12.1. The VanillaBP adapter asked for the same in its question 1.

**Answer:** 2026-12-14, adapter owner: planned to implement that gap in ZenBPM. The answer to a publication will
name the instance. No engine version is named yet; until the pin carries the change, the token and the lookup of
D24 stay.

2026-12-28: implemented in the engine's branch `feature/process-engine-api-enablement` (#1006), which is now the
pin. The answer carries `processInstanceKey` and `outcome`, `started` or `correlated`. The token and the lookup are
not built (D38). Tried on a running engine.

### 2. Will a user task carry more than an assignee?

**Why it matters.** Task-list applications built on the API show who may take a task, when it is due, how urgent
it is and which form to render. With an assignee and nothing else, a task can be offered only to one named
person: work cannot be handed to a group, and deadlines cannot be shown. The answer decides whether the adapter
serves task lists beyond the simplest ones.

**Found.** The engine reads `assignee` and `candidateGroups` from `assignmentDefinition`
(`zenbpm/pkg/bpmn/model/extensions/assignment_definition.go`). Only the assignee is stored on the job. Candidate
users, due date, follow-up date, priority and form key are not read. The API has modification commands and meta
keys for all of them, and task-list applications built on the API use them.

**Could the job's input variables carry them?** The ZenBPM team asked this on 2026-12-28, as an alternative to
storing each attribute on the job. For reading, yes, and the pieces exist:

- A user task's input mappings are evaluated when the task is entered, and the result is stored as the job's
  `inputVariables` (`createInternalTask` and `createJob` in `zenbpm/pkg/bpmn/jobs.go`). `GET /jobs` returns them
  with every job (`Job` in `zenbpm/openapi/api.yaml`), so the adapter's look at the user tasks already has them.
- ZenBPM does this for forms: the form schema travels in the input variable `ZEN_FORM`
  (`zenbpm/docs/getting-started/orchestrate-human-tasks.mdx`, `zenbpm/test/e2e/user_task_zen_form_test.go`).
- Camunda 8 does the same for its job-based user tasks, with the job's headers as the carrier. The Camunda 8
  adapter reads candidate users, candidate groups, due date, follow-up date and form key from there
  (`toTaskInformation` in its `TaskInformationExtensions.kt`).

It has four limits:

| Limit | Why |
|---|---|
| The assignee cannot move there | It changes after the task was created (`POST /jobs/{key}/assign`), and `GET /jobs` filters by it. Input variables are written once, when the job is created, and no call changes them. The assignee stays a field of the job. |
| The attributes can be read, not changed | For the same reason. The API's commands that change candidates and dates would keep throwing (D20), unless a call is added that changes a job's variables. |
| The engine cannot filter by them | `GET /jobs` filters by assignee, type, state and instance. "The tasks of group X" is not a query. This adapter does not need it, because the API hands every task to the application, which filters itself. A task list that asks the engine directly would need it. |
| Names can collide | A job's `inputVariables` hold a copy of the instance's variables beside the mapped ones. A process variable named `dueDate` would be read as the task's due date. The names have to be reserved, in the style of `ZEN_FORM`. |

The variables can be filled in two ways:

1. By the model. Every user task maps the values to the reserved names with input mappings. This works at the
   pin with no engine change. But every model has to follow the convention; a model moved from Camunda 8 says
   the same with `assignmentDefinition` and `taskSchedule` and would have to be rewritten; and `candidateGroups`
   of `zenbpm:assignmentDefinition`, which the engine reads already, would stay unused beside it.
2. By the engine. Where `createJob` evaluates the assignee today, it also evaluates candidate groups, candidate
   users, due date, follow-up date, priority and form key from the model's extension elements, and writes the
   results into the job's input variables under the reserved names. No new column and no change to the schema of
   the API; the model keeps the shape of Camunda 8.

**Plan meanwhile.** The meta keys are absent and the commands throw (D20, D21).

**Recommendation.** In order of fit for the adapter:

1. The engine fills reserved input variables (way 2 above). The adapter fills the meta keys from them; the
   commands that change candidates and dates keep throwing. This is the smallest engine change that gives a task
   list groups, dates and a form key, and E12.3 shrinks to it.
2. The model fills the same reserved names (way 1 above), for the time before the engine does. The names must be
   agreed first and be the same in both ways, so that neither a model nor an application changes when the engine
   takes over.
3. Stored attributes with calls to change them, as E12.3 first proposed. Only this gives the modification
   commands of the API in full, and a query by group.

**Answer:** 2026-12-28, ZenBPM team: thanks for the recommendation, but for now this is not supported. A user
task carries an assignee and nothing else, neither as stored attributes nor in reserved input variables. The
adapter stays as planned: the meta keys are absent and the commands that change candidates and dates throw (D20,
D21).

### 3. Does `POST /v1/jobs/{key}/assign` clear the assignee when it is given an empty string?

**Why it matters.** Handing a task back so that somebody else can take it is a basic action of a task list, and
the API has `UnassignTaskCmd` for it. Without a way to clear the assignee the command would have to throw. The
way that exists is undocumented, so the engine could change it and the adapter would break with no compile error
to show it.

**Found.** The request requires `assignee` as a string (`zenbpm/openapi/api.yaml`, `assignJob`). The REST handler
passes the value on unchanged (`zenbpm/internal/rest/server.go`, `AssignJob`). Whether an empty string is stored
as "no assignee" is not documented.

Read further at `b04e7d0f`, not run: the partition leader turns an empty string into "no assignee"
(`AssignJobToAssignee` in `zenbpm/internal/cluster/server/server.go`), and `JobAssignByKey` in
`zenbpm/pkg/bpmn/jobs_api.go` stores that. The job is then listed without the `assignee` field. A user task whose
model names no assignee is listed with `"assignee": ""` instead (`zenbpm/test/e2e/user_task_assignment_test.go`),
so "no assignee" has two forms. No test of the engine covers clearing an assignee through this call.

**Plan meanwhile.** `UnassignTaskCmd` is not implemented; story S6.3.1 measures what the engine does.

**Recommendation.** Document that an empty assignee clears it, or add an unassign call.

**Answer:** 2026-12-14, edited 2026-12-28, adapter owner: a null or an empty assignee clears the assignee, and
`zenbpm/openapi/api.yaml` will be changed to document it. `UnassignTaskCmd` is no longer blocked.

At the pin only the empty string is sure to work. The schema of `assignJob` requires `assignee` as a string that
is not nullable, and the engine checks every request against the schema (`OpenAPIValidator` in
`zenbpm/internal/rest/server.go`), so a null is expected to be answered `400` there; this was read, not run. The
adapter sends an empty string, which clears the assignee at the pin and after the change.

2026-12-28: implemented (#1008), and the pin moved to a commit that carries it. `null` and the empty string both
clear the assignee, a request without the property is refused with `400`, and `api.yaml` says so. Tried on a
running engine: v1.11.0 answers a `null` with `400`, as was expected, and the new pin with `204`. The adapter still
sends the empty string (D20). An unassigned job keeps its two forms, absent and empty (D21).

### 4. Are user-task events planned?

**Why it matters.** User-task delivery is the largest piece of machinery the adapter has to build itself, and
this is the biggest design question still open. With polling, a task appears up to one poll interval late, a
cancellation is only inferred from a task's absence, and each look lists every open user task, so the load on the
engine grows with the number of open tasks times the number of applications. Events would remove the polling, the
delay and that load.

**Found.** No call reports that a user task was created, reassigned or cancelled, and the stream never pushes a
terminated job. Listing the active user-task jobs is the only way to learn any of it.

**What the adapter needs.** `TaskSubscriptionApi` of the Process Engine API promises an application four moments
in the life of a user task. Task lists are built on them.

| Moment | What the API delivers | How the adapter can see it today |
|---|---|---|
| The task is created | the task with its id (the key of the user task's job) and its assignee | by listing the active jobs |
| The assignee or the payload changes | the task again, with reason `assign` or `update` | by comparing two lists |
| Somebody else completes the task | a termination with reason `complete` | by its absence from the next list |
| The task is cancelled: the instance is cancelled, or a boundary event leaves the task | a termination with reason `delete` | by its absence from the next list |

**Why execution listeners do not solve it.** Execution listeners run on user tasks since PR #913
(`zenbpm/docs/reference/bpmn/execution-listeners.md`), so they are the obvious candidate. They fail on each
point:

| Point | What an execution listener does | Evidence |
|---|---|---|
| Creation | A `start` listener runs before the user task's job exists. Its job has a key of its own; the key of the user task's job, which is the task id an application completes, is not known yet. | "The life of an element with listeners", steps 2 and 3 |
| Reassignment | Nothing runs. The event types are `start` and `end` only, and `POST /jobs/{key}/assign` stores the assignee and does nothing else. | `JobAssignByKey` in `zenbpm/pkg/bpmn/jobs_api.go` |
| Cancellation | Nothing runs. An element left by a boundary event runs no `end` listener, and cancelling the instance terminates the jobs without one. | same page: "An element left by a boundary event ... runs no `end` listener"; "Cancelling the instance terminates whichever job the token waits for" |
| Completion | An `end` listener runs, after the output mappings. This is the one moment a listener covers. | same page, steps 4 and 5 |
| It must not hold the process | A listener is a job the token waits for. While no worker completes it, the user task is not created or the process does not move on; a listener that fails raises an incident. A report of what happened must never do that. | same page, "A token which enters the element stays in it across several jobs" |
| It must work for any model | A listener is declared in the model, on every user task. Models written for the API or moved from Camunda have none, and the adapter cannot add them. Listeners do not run on a multi-instance activity at all. | same page, first section |
| Several applications watch | A job is handed to one worker. A task list and a second application cannot both be told. | job locking, `zenbpm/docs/reference/jobs.md` |

The extension of execution listeners to more element types (step 2 of the listener redesign that followed PR
#913: sub-process, call activity, receive task, catch events, per-iteration multi-instance) changes none of these
rows. Listeners already run on user tasks, and the limits above are theirs.

The nearest feature of Camunda 8 is the task listener (creating, assigning, updating, completing, cancelling).
The engine refuses it at deployment: "the engine runs no task listeners"
(`zenbpm/pkg/bpmn/model/bpmn20/execution_listener_validation.go`). Task listeners would cover reassignment and
cancellation, but they are jobs declared in the model too, so the last three rows of the table would still hold.

**Plan meanwhile.** The adapter lists the active user-task jobs every few seconds (D17). The cost of a look grows
with the number of open user tasks on the engine, for every application that polls.

**Recommendation.** In order of fit for the adapter:

1. Events on the stream for jobs of element type `USER_TASK`: created, assigned, completed, terminated. They take
   no lock, hold no token, need nothing in the model and reach every subscriber. E12.2. The VanillaBP adapter
   asked for the same as its E13.5.
2. A job list that can be asked for what changed since a point in time, terminated jobs included. The adapter
   still polls, but a look costs what changed, not what is open.
3. Task listeners as in Camunda 8. They cover the moments, but need a listener on every user task of every model
   and hold the token.

**Answer:** 2026-12-28, ZenBPM team: meanwhile the adapter uses polling. There are no user-task events for now,
and whether and when they come is not decided. The adapter stays as planned (D17): it lists the active user-task
jobs at a fixed rate and derives creation, change and end by comparing the lists.

2026-12-28, adapter owner: user-task delivery gets a third strategy, `DISABLED`, beside `SCHEDULED` and `CUSTOM`.
It switches the polling off and refuses subscriptions for user tasks (D17). The property can be set as an
environment variable.

2026-12-28, review of the plan: one correction to the table under "What the adapter needs". Absence from a list is
not enough to tell that a task ended, because a list by pages can skip a task that is still active. The adapter
reads a missing task by its key, and that also tells a completion (`complete`) from a cancellation (`delete`)
(D17). The answer stays as it is.

### 5. Can completion variables reach the process without output mappings?

**Why it matters.** It touches every `completeTask` with a payload, for service tasks and user tasks alike.
Models moved from Camunda have no output mappings and expect the payload in the process; without help they lose
it silently. The answer decides whether the adapter's write before the completion, which is two calls and not
atomic, is a stopgap or permanent, and whether its default goes against what the maintainers intend.

**Found.** A task propagates only its mapped outputs (`PropagateOnlyMappedOutputs` in
`zenbpm/pkg/bpmn/runtime/varholder.go`). Models written for Camunda 8 and for this API usually have no mappings
and rely on completion variables being merged into the process. The VanillaBP adapter raised this as its question
4, and the maintainers leaned towards keeping the behaviour.

**Plan meanwhile.** The adapter writes the payload to the instance, then completes (D13). Two calls; not atomic.

**Recommendation.** Keep the default and add an option: an engine setting, or a flag on the completion request,
that merges unmapped variables as Camunda 8 does. E12.5.

**Answer:** 2026-12-14, adapter owner, not yet confirmed by the maintainers: the rule is intended. The maintainers
want the instance's variables free of anything no output mapping names, and the one job that writes without a
mapping is that of an `end` execution listener (`zenbpm/docs/reference/bpmn/execution-listeners.md`). The option
of E12.5 should not be expected. Whether the adapter keeps writing every completion payload to the instance
(D13) is open.

2026-12-14, adapter owner: D13 now has a property with two values. `WRITE_TO_INSTANCE`, the default, keeps the
write; `MAPPED_ONLY` sends the payload with the completion only and leaves the rest to the model's output
mappings.

2026-12-28, ZenBPM team and adapter owner: no property and no write by the adapter. The payload is sent with the
completion only, and the model's output mappings decide what reaches the process (D13). The team's reasons: a
process moved from Camunda 8 has to be migrated anyway, and it should be adjusted to ZenBPM's rules. This also
confirms that the rule is intended.

### 6. Can the engine's clock be moved in tests?

**Why it matters.** Without it the timer suite of the API's contract cannot run, so the adapter cannot claim that
part of the contract. It also limits everybody who tests a process on ZenBPM: a timer of hours or days can only
be tested by shortening it in a model made for the test, which is then not the model that goes to production.

**Found.** No call moves time. `POLL_TIMER_DELAY_SECONDS` (`zenbpm/pkg/bpmn/engine.go`) only sets how often due
timers are looked for. The timer contract suite of the API requires `timePasses(Duration.ofMinutes(5))`.

**Plan meanwhile.** `supportsTimeTravel()` is `false`; the suite is excluded; the adapter's own timer test waits
two real seconds.

**How big the change would be.** Read from the engine at the pin, not prototyped. A timer is found and fired in
three steps: every `POLL_TIMER_DELAY_SECONDS` the timer manager asks the storage for the timers due before the
next poll (`FindTimersTo`), starts one waiter per timer that sleeps until its due date, and fires it
(`zenbpm/pkg/bpmn/timer_manager.go`). Three designs follow from that:

| Design | What changes in the engine | Size | Risk |
|---|---|---|---|
| A. A clock for the whole engine | Every read of the time goes through a clock that a test can offset: about 90 places in `zenbpm/pkg/bpmn` alone, more in the job manager (locks, retry backoff) and the partition code, and `now()` in expressions | large | high: it touches locks, backoff and timestamps in production paths |
| B. A clock for timers only | The 12 reads of the time in the five `timer*.go` files go through an offset; the timer manager polls again and re-arms its waiters when the offset changes | medium | medium: timers and everything else then disagree about the time |
| C. Move the timers, not the clock | One test-only call "advance timers by a duration": per partition, move the due date of every waiting timer earlier, drop the waiters and poll at once. No read of the time changes | small to medium | low: one new entry point, nothing changed on existing paths |

Design C needs: a storage method with its implementations and storage test; one engine function; a "poll now"
signal in the timer manager; a call to every partition leader in `zen_cluster.proto`; an endpoint in
`zenbpm/openapi/system.yaml`, refused unless the engine was started in a test mode; tests and a page of
documentation. It is enough for the contract: after `timePasses(5 minutes)` a five-minute timer is due and fires.
It moves every waiting timer, not only the timer subscriptions of running instances: the engine keeps those and
the timer start events of deployed definitions as one kind of record (`Timer` in
`zenbpm/pkg/bpmn/runtime/types.go`), and `FindTimersTo` reads both. So a process that a timer start event would
start in five minutes is started as well.
What it does not do: `now()` in an expression and the timestamps the engine writes stay on the real time, and a
job that waits out a retry backoff or holds a lock is not affected.

Without any engine change, a test can already shorten the wait: a timer of seconds in the model and
`POLL_TIMER_DELAY_SECONDS=1` on the test engine. That is what the plan does.

**Recommendation.** If the timer suite is wanted, design C: a test-only call that advances the waiting timers,
refused unless the engine was started in a test mode. E12.8. Otherwise leave it: the adapter's own timer test
covers timers.

**Answer:** 2026-12-28, adapter owner: design C is accepted. ZenBPM gets a test-only call that advances the
waiting timers by a duration, refused unless the engine was started in a test mode. The clock itself is not made
movable. No engine version is named yet. Until the pin carries the call, `supportsTimeTravel()` stays `false`,
the timer suite stays excluded and the adapter's own timer test stays; afterwards the adapter implements
`timePasses` with the call and runs the suite.

2026-12-28, adapter owner: confirmed in its engine-wide form. The call advances every waiting timer, those of
running instances and the timer start events of definitions, because `timePasses(duration)` of the API names no
instance and a process started by a timer has none yet. An optional process instance key on the same call, which
would limit it to that instance's timers, may be added if several tests are to share one engine; the adapter
uses the call without it.

2026-12-28: implemented (#1009) as `POST /system/v1/timers/advance`, with the optional process instance key, and
refused with `403` unless `CLUSTER_ENGINE_TEST_MODE` is on. It returns after the due timers have fired. The pin
carries it: `supportsTimeTravel()` is `true`, and the timer suite runs (D33). Tried on a running engine: an instance
waiting for a five-minute timer had completed when the call returned.

### 7. Are signals planned?

**Why it matters.** `SignalApi` is one of the nine interfaces of the API, and an application that uses signals
cannot move to ZenBPM. The answer decides whether the adapter's refusal is a placeholder or lasting, what the
reference page tells users, and whether the signal scenario of the contract will ever run.

**Found.** Signal events are listed as not yet supported
(`zenbpm/docs/reference/bpmn/supported-elements/index.mdx`); a model with one does not deploy.

**Plan meanwhile.** `SignalApi` refuses (D26).

**Recommendation.** No urgency from this adapter. A date or a "not planned" would let the reference page say
which. E12.6.

**Answer:** 2026-12-14, adapter owner: signals are not planned in ZenBPM. `SignalApi` keeps refusing (D26), and
the reference page says "not planned".

### 8. Do simultaneous start messages of one name still lose starts?

**Why it matters.** A start that is answered `201` and starts nothing is a silent loss: the application believes
a process is running. The answer decides whether the adapter must send publications one after another, which
costs throughput and does not protect two application instances from each other, and whether the adapter can
promise at all that a successful start by message started an instance.

**Found.** The VanillaBP adapter measured at commit `bdd795a3` that some of several simultaneous start messages
were answered `201` and started nothing (its GAPS 30). This plan did not measure it at `b04e7d0f`.
The path is still in the code at `b04e7d0f`: `handleStartEventInstanceCreation` returns without an error when it
finds the subscription already consumed by another publication, and the caller answers `201`. A comment there
calls this deduplication of at-least-once delivery, so the maintainers may see it as intended.

**Plan meanwhile.** The adapter sends publications of one message name one after another within an application
instance (D24). Two application instances can still collide. Story S5.2.1 measures the behaviour at the pin.

**Recommendation.** If it still happens: a fix in `zenbpm/pkg/bpmn/start_event_instance_creation_handler.go`, so
that a publication that loses the race is applied to the new subscription or answered with an error.

**Answer:** 2026-12-28, ZenBPM team: fix it in ZenBPM. A start message that is answered `201` must start an
instance; the lost start is a defect of the engine, not intended behaviour. No engine version is named yet. Until
the pin carries the fix, the adapter keeps sending publications of one message name one after another (D24);
afterwards that is dropped.

2026-12-28: fixed (#1007), and the pin carries it. Of fifty start messages sent at once, v1.11.0 answered 28 with
`201` and started 7 instances; the new pin answered all fifty with `201` and started fifty. The adapter sends
publications in parallel (D38). A receive task that starts instances still has one active instance at a time; a
message that finds it taken is now answered `404` instead of `201`.

## To the adapter owners

### 9. Which licence?

**Why it matters.** It has to be settled before the first commit: every source file carries a licence header, and
the code ported from the Apache-2.0 Camunda 8 adapter must keep its licence. A licence is hard to change once
others have contributed or a release is out. It also decides whether a company can use this adapter under the
same terms as the other adapters of the API.

**Found.** The Camunda 8 adapter and the whole bpm-crafters family are Apache-2.0. The VanillaBP adapter is MIT,
with Apache-2.0 headers on files adapted from VanillaBP. The engine is AGPL or enterprise.

**Plan meanwhile.** Nothing is licensed until the first code is committed.

**Recommendation.** Apache-2.0 (D36). Code ported from the Camunda 8 adapter then keeps its licence without a
second header scheme, and the adapter fits beside the other adapters. The client ported from the VanillaBP
adapter is pbinitiative's own code.

**Answer:** 2026-12-14, adapter owner: Apache-2.0, as recommended.

2026-12-14, adapter owner: the copies of the engine's `api.yaml` and `zenbpm.proto`, and the classes generated
from the proto, stay MIT, as in the VanillaBP adapter and in `zenbpm-java-client`. A `NOTICE` file says so (D36).

2026-12-14: in the engine's repository the two files are under the AGPL or the enterprise licence, and nothing
there grants MIT. The line above holds only once question 17 is answered.

2026-12-14: question 17 is answered. The copies are handled as in the VanillaBP adapter.

2026-12-14, adapter owner: the two copies and the classes generated from the proto are Apache-2.0, not MIT, so
that they go along with the licence of the adapter (D36).

### 10. An own root POM, or the bpm-crafters parent?

**Why it matters.** The very first story builds on it. It decides who controls the release configuration and when
dependency upgrades arrive: pbinitiative, or the organisation that owns the parent.

**Found.** The bpm-crafters adapters inherit `dev.bpm-crafters.maven.parent:maven-parent`, which carries the
Kotlin setup and that organisation's release configuration. The VanillaBP adapter has no parent.

**Plan meanwhile.** S1.1.1 writes an own root POM and copies the Kotlin setup.

**Recommendation.** An own root POM. The release configuration of a parent that belongs to another organisation
would have to be overridden, and its upgrades would arrive on their schedule.

**Answer:** 2026-12-14, adapter owner: an own root POM, as recommended. It does not inherit
`dev.bpm-crafters.maven.parent:maven-parent`.

### 11. Which Maven coordinates and packages?

**Why it matters.** Coordinates and package names become public with the first release: every user's build file
and every import names them, and changing them later breaks every user. A package under `dev.bpmcrafters` would
also claim a namespace that belongs to another organisation.

**Found.** bpm-crafters uses group `dev.bpm-crafters.process-engine-adapters`, artifacts
`process-engine-adapter-<engine>-<module>`, packages `dev.bpmcrafters.processengineapi.adapter.<engine>`.
pbinitiative publishes under `org.pbinitiative.zenbpm`.

**Plan meanwhile.** D2: group `org.pbinitiative.zenbpm`, artifacts `process-engine-adapter-zenbpm-<module>`,
packages `org.pbinitiative.zenbpm.processengineapi.adapter`.

**Recommendation.** As D2 says. If the adapter is ever donated to bpm-crafters, the coordinates would change
then.

**Answer:** 2026-12-14, adapter owner: as recommended. Group `org.pbinitiative.zenbpm`, artifacts
`process-engine-adapter-zenbpm-<module>`, packages `org.pbinitiative.zenbpm.processengineapi.adapter`. S11.2.2
is no longer blocked.

### 12. Which property prefix?

**Why it matters.** Every application's configuration file uses the prefix, so changing it after a release breaks
every configuration. It also decides whether moving an application from another engine to ZenBPM means changing
one word or rewriting the configuration.

**Found.** The other adapters use `dev.bpm-crafters.process-api.adapter.<engine>`.

**Plan meanwhile.** `dev.bpm-crafters.process-api.adapter.zenbpm` (D30).

**Recommendation.** Keep the common prefix. An application that moves between engines then changes one word, and
tools that know the prefix find the adapter. The alternative, a `zenbpm.` prefix, would mark the adapter as
foreign for no gain.

**Answer:** 2026-12-14, adapter owner: `dev.bpm-crafters.process-api.adapter.zenbpm`, as recommended. S7.1.1 is no
longer blocked.

### 13. Should the adapter be listed with the bpm-crafters adapters, and should the contract suites change?

**Why it matters.** The listing is how users of the API learn that an adapter for ZenBPM exists. The contract
suites decide how conformance is claimed: either the whole contract was run with the unsupported scenarios
skipped by declaration, or most of it was run with tests of the adapter's own in place of the rest.

**Found.** `process-engine-api-docs` imports each adapter's `docs/` from its repository; all listed adapters are
in the bpm-crafters organisation. Two contract suites cannot run on ZenBPM as written: message and signal are one
suite with one model, and the timer suite requires time travel.

**Plan meanwhile.** The three documentation pages are written in the shape the site imports. The suites are
excluded and replaced by tests of the adapter's own (S8.2.2).

**Recommendation.** Ask the bpm-crafters maintainers two things: whether an adapter from outside is listed, and
whether the contract may split message from signal and let a suite be skipped by a capability, as time travel
already is one. Both changes would help any engine without signals.

**Answer:** 2026-12-14, adapter owner, two decisions.

Listing: meanwhile the documentation is written in the shape the site imports, so that the bpm-crafters
maintainers can include an adapter from outside their organisation in future. The listing itself is left for
later.

Contract: the contract may split. The adapter runs the message scenario apart from the signal scenario, as
S8.2.2 describes, and proposes the split of `MessageAndSignalCompatibilitySuite` to the bpm-crafters maintainers.
That suite lives in their `process-engine-api-testing`, so the split there needs their agreement. Skipping a suite
by a declared capability, the other half of the recommendation, is not decided.

S8.2.2 and S11.2.3 are no longer blocked.

### 14. One client library for both pbinitiative adapters?

**Why it matters.** With two hand-written clients and two sets of copied engine files, every move to a new engine
version and every fix in the client is done twice, and the two can come to behave differently on reconnects and
errors. The answer decides how the modules are cut now and what maintenance costs later.

**Found.** After this project's epic 2 there are two copies of the ZenBPM client: Java in the VanillaBP adapter,
Kotlin here. Both follow the same pinned contract files. The official `zenbpm-java-client` is a third client.

**Plan meanwhile.** The copy here lives in a module of its own (D3, D4).

**Recommendation.** Decide after epic 4, when it is known how far the two copies have drifted. The likely end
state is one library, in Java so that both adapters and Quarkus can use it, either as a new artifact or as an
improved `zenbpm-client-core` that gains the client id, lock extension and reconnect logic.

**Answer:** 2026-12-15, adapter owner: no shared library. Each adapter keeps its own client and its own copies of
the engine's files. This adapter pins one concrete version of ZenBPM and writes a warning when it is started
against another one (D6).

### 15. Is a token variable in the process acceptable for a start by message?

**Why it matters.** The token is a variable the adapter puts into the process instances of its users: visible to
the model, in the UI and in the history, which is the kind of pollution the maintainers want to avoid. Without it
a start by message returns no instance id and one scenario of the API's contract fails. That trade-off is the
owners' to make.

**Found.** Without the instance key in the engine's answer (question 1), the adapter can find the started
instance only by something it put into it. D24 proposes a variable `zenbpmStartToken`. It stays in the instance
and is visible to the model and in the UI.

**Plan meanwhile.** S5.2.2 is blocked on this answer. S5.2.1 delivers a start by message without an instance id.

**Recommendation.** Accept the token, on by default, with the switch to turn the lookup off; replace it when
question 1 is answered with an engine change. The alternative is to return an empty instance id always, which
makes the alternate-start contract scenario fail.

**Answer:** 2026-12-14, adapter owner: accepted as recommended. A start by message adds `zenbpmStartToken` and
looks the instance up, on by default, with the switch to turn the lookup off. The token is replaced when question
1 is answered with an engine change. S5.2.2 is no longer blocked.

2026-12-28: no longer needed. The engine names the instance (question 1), so the adapter adds no variable (D38).

### 16. Should a tenant restriction be refused or ignored?

**Why it matters.** Applications written for several engines often pass a tenant on every call. Refusing it stops
such an application at its first call until it is changed. Ignoring it lets an application believe its data is
separated by tenant when it is not. The choice is between a loud failure early and a false sense of isolation.

**Found.** The engine has no tenants. Applications written for several engines may pass `tenantId` everywhere.

**Plan meanwhile.** Refused (D27).

**Recommendation.** Refuse by default. If single-tenant applications ask for it, add a property that accepts one
configured tenant id and treats it as "no tenant", never a silent ignore of any value.

**Answer:** 2026-12-28, adapter owner: silent. A tenant is accepted on every command and subscription and
ignored, with no error and no warning (D27).

## To the ZenBPM maintainers, added later

### 17. Under which licence may an adapter ship copies of `api.yaml` and `zenbpm.proto`?

**Why it matters.** The engine is under the AGPL. The adapter's jar carries classes generated from the engine's
proto, and an application that links the jar must be sure the AGPL does not reach it; otherwise a company cannot
use the adapter in a closed-source application. Only the holder of the rights to the engine can grant another
licence, so the adapter cannot settle this alone.

**Found.** In the engine's repository both files are under its default licence, AGPL-3.0-or-later or the
enterprise licence. `zenbpm/LICENSING.md` lists the files under another licence, and these two are not among
them. `zenbpm/openapi/api.yaml` names the AGPL in its own `info.license`.

Two repositories of pbinitiative ship copies as MIT all the same. `zenbpm-java-client` is MIT and holds both
files; its copy of `api.yaml` still names the AGPL in its text and carries no note. The VanillaBP adapter holds
both files, and its decision 76 says the Process Builders Initiative owns the engine and distributes the copies
and the generated code under MIT, "confirmed by the maintainers on 2026-12-11". Neither statement is written in
the engine's repository.

Whether the Initiative may do so rests on the contributor licence agreement. `zenbpm/LICENSE.md` describes it as
the right to distribute contributions "under both the AGPL and the Enterprise license"; the text of the agreement
itself was not read for this plan.

**Plan meanwhile.** D36 treats the copies and the classes generated from the proto as MIT, on the strength of
the confirmation given to the VanillaBP adapter. No jar with the copies or the generated classes is released
before this question is answered (S11.2.2).

**Recommendation.** List `openapi/api.yaml` and `pkg/zenclient/proto/zenbpm.proto` in the engine's
`LICENSING.md` under MIT, after checking that the contributor licence agreement allows it. One change there
settles it for this adapter, for the VanillaBP adapter and for the Java client, and the copies can then point to
it. If the answer is no, this adapter keeps no copy of `api.yaml`: its REST client is hand-written and needs the
file only for a check, which can read it from the engine's repository at the pinned commit. The proto is harder,
because the stream's classes are generated from it; that case needs its own decision.

**Answer:** 2026-12-14, adapter owner: `api.yaml` and `zenbpm.proto` are copied into this adapter just as the
VanillaBP adapter does it. Both come from the engine at the pinned commit; each copy starts with lines naming
that commit and the MIT licence; `NOTICE` says the same; a script checks the copies against the engine. The
basis for MIT is the one the VanillaBP adapter has, the maintainers' confirmation in its decision 76. The release
is not held back for it. Listing the two files in the engine's `LICENSING.md` remains recommended and is not yet
done.

2026-12-14, adapter owner: the licence of the two copies is Apache-2.0, not MIT, so that it goes along with the
licence of the adapter. Everything else stays as above: copied from the engine at the pinned commit, first lines
naming the commit and the licence, `NOTICE`, the check script. The maintainers' confirmation in the VanillaBP
adapter's decision 76 names MIT; Apache-2.0 for these files is new with this adapter. A listing in the engine's
`LICENSING.md` should therefore name Apache-2.0, alone or beside MIT.

### 18. Can the engine answer a decision whose result is not an object?

**Why it matters.** `EvaluateDecisionApi` has `asList()` for tables that collect several results, and `asType()`
for a single value. At the pinned commit an application cannot use a `COLLECT` table at all, and a table whose
single output has no name fails as well. Both are common, and both work on Camunda 8.

**Found.** `POST /v1/decision-definitions/{decisionId}/evaluate` answers `500` for them (tried on 2026-12-28 at
`cb4b5592`: `COLLECT` with a named and an unnamed output, `FIRST` with an unnamed output; `FIRST` with a named
output works). `EvaluateDecision` in `zenbpm/internal/rest/server.go` reads the result into a
`map[string]interface{}`, and a list or a bare value does not fit. The evaluation itself succeeds. In
`zenbpm/openapi/api.yaml` the result is an object too.

**Plan meanwhile.** Decisions are supported for results that are objects; the others fail the future (D29, G27).

**Recommendation.** Fix it in the engine, beside the four changes already in
`feature/process-engine-api-enablement` (E12.13): let the output be any JSON value in `api.yaml` and pass it on as
it is.

**Further findings of 2026-12-28.** `RULE ORDER` tables, `COLLECT` with an aggregation and an unnamed output, and
literal expressions with a string or number fail in the same way. The evaluation is stored before the answer fails,
and `GET /v1/decision-instances/{key}` shows the right value. A second fault is in the same lines: each required
decision is reported with the output of the decision that was asked for.

**Answer:** 2026-12-28, adapter owner: it is fixed in the engine, in the branch the adapter is pinned to. The work is
item 5 of `plans/process-engine-api-enablement-prompts.md` in the engine's checkout. When it is merged, the pin moves
and G27 closes.

2026-12-29: fixed (#1011), and the pin carries it (`a1c174fe`). Lists, bare values and `null` are answered as they
are, and each required decision has its own output. Tried on a running engine with the decisions that failed before.
G27 is closed, and D29 says how each kind of result is mapped.

## To the adapter owners, added later

### 19. Should the client and the core stay on JVM 17, or should everything move to 21?

**Why it matters.** D1 says "Kotlin on JVM 17" because every bpm-crafters adapter was. That is no longer true, and
the oldest Java an adapter runs on is a promise its users build on: raising it later is a breaking change.

**Found.** Read from the class files on Maven Central on 2026-12-29: `process-engine-api` and `process-engine-api-impl`
1.8 are compiled for Java 17. `process-engine-api-lifecycle-spring-boot` from 2026.11.2 on, `process-engine-api-testing`
from 2026.11.1 on and `process-engine-worker` from 0.9.0 on are compiled for Java 21. The last versions for Java 17
were built against version 1.7 of the API. The Camunda 8 adapter compiles everything for 21.

**Plan meanwhile.** Decision 43 in [DECISIONS.md](../DECISIONS.md): `zenbpm-client`, `zenbpm-core` and
`zenbpm-test-container` run on JVM 17, `zenbpm-spring-boot-starter`, `zenbpm-testing` and the examples need JVM 21. CI
builds the first group on JDK 17 and everything on JDK 21.

**Recommendation.** Leave it so. The split costs one Maven profile and one more CI job. It can end at any time by moving
the first group to 21; then the check `build` would run on JDK 21 as well.

**Answer:** 2026-12-29, maintainer: Java 21. Every module moves to it, the client, the core and the test container too. That
was not the recommendation. Decision 45 records it and replaces 43.
