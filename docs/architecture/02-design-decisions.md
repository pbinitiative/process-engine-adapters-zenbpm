# 02. Design decisions (draft)

This is the draft of the future `DECISIONS.md`. An entry moves into the repository's log when the first story
relies on it; from then on the entry there is the one that counts. Numbers are given once and never reused. An entry
that is replaced stays, with a note that names its successor.

Three entries record what the user decided on 2026-12-13: Kotlin (1), the ported client (4), Spring Boot first
(30). The rest are proposals of this plan. Entries that wait for an answer say so and name the question in
[../open-questions.md](../open-questions.md).

G*n* points to [03-deviations-and-gaps.md](03-deviations-and-gaps.md).

Marks of the form *Reviewed 2026-12-28* name what a review of the plan changed. The review was done by four
independent reviewers and checked against the sources; statements that name a trial were run against the engine at
`cb4b5592`, the pin of that day, unless they say otherwise. They hold at the pin (see
[the pin](../README.md#the-engine-the-plan-is-written-against)).

## Foundation

### 1. The adapter is written in Kotlin for JVM 17 and built with Maven

Every bpm-crafters adapter is Kotlin on JVM 17, and the Process Engine API itself targets JVM 17. Following them
lets the structure of the Camunda 8 adapter be ported class by class and keeps the adapter usable wherever the
API is. Code style follows the Camunda 8 adapter: two-space indentation, constructor injection, private top-level
loggers. The build compiles on JDK 17 and is also run on JDK 21 in CI.

*Superseded in part on 2026-12-29 by decision 45 in [DECISIONS.md](../../DECISIONS.md): every module runs on Java 21, and CI
builds on JDK 21 only. Decision 43, which kept client and core on JVM 17, is superseded as well.*

### 2. The artifacts live under `org.pbinitiative.zenbpm`, and no package starts with `dev.bpmcrafters`

The adapter is published by pbinitiative, which owns the `org.pbinitiative.zenbpm` namespace on Maven Central.
Artifacts are named `process-engine-adapter-zenbpm-<module>`, after the bpm-crafters pattern. Packages start with
`org.pbinitiative.zenbpm.processengineapi.adapter`. A package under `dev.bpmcrafters` would claim a namespace that
belongs to another organisation and could collide with a later bpm-crafters module. Settled by the answer to question 11 on 2026-12-14.

### 3. The modules are client, core, Spring Boot starter, testing, test container, shared test fixtures, BOM and examples

This is the layout of the Camunda 8 adapter plus two modules. Engine translation belongs in core, bean wiring and
properties in the starter, the `ProcessTestInitializer` in testing.

The client has a module of its own because it knows the engine and nothing of the Process Engine API: core
translates, the client only talks to ZenBPM, and a later Quarkus extension uses it as it is. It is not meant to
become a library shared with the VanillaBP adapter (answer to question 14 of 2026-12-15).

The engine container has a module of its own because the client and core test against it, and the testing module,
which publishes it to applications, depends on core. Inside the testing module it would close a circle that Maven
refuses. The VanillaBP adapter separates it for the same reason. *Reviewed 2026-12-28.*

### 4. The engine client is ported from the VanillaBP adapter and written against pinned copies of the engine's contract

The client is a hand-written REST client on `java.net.http.HttpClient` with Jackson, and gRPC stubs generated
from `zenbpm.proto` for the stream. `api.yaml` and `zenbpm.proto` are copied from the engine at the pinned commit
and are Apache-2.0 here (D36), and a script fails the build when the copies differ from the engine at that commit. The VanillaBP adapter's client
is tested against this engine release by release and carries its reconnect, keepalive and error handling; a
fresh client would have to learn the same lessons again. The official `zenbpm-java-client` is not used: its stream sends no client id
and extends no locks, and it brings OkHttp and Gson. Two copies of the client now exist in pbinitiative, and
that is intended: each adapter keeps its own (answer to question 14 of 2026-12-15).

### 5. The stream delivers, and REST does everything else

Jobs arrive on the stream. Completion, failure and lock extension go over REST, although the stream offers them
too. A REST call answers with a status the error classification can read, and it does not depend on the stream
being connected at that moment: a task can be completed while the stream reconnects. This is VanillaBP adapter
decision 9, kept.

### 6. Each adapter release is tested against one engine release, pinned by image digest

The build names the engine by release tag, commit and image digest. A released adapter states the engine release
it was tested with and promises nothing for newer ones. At startup the adapter reads `GET /system/status`, logs
the engine's version and commit, and warns when it is not the tested commit. It compares the commit and not the
version, because an engine built from a branch reports the version of the last release. `git.commitId` holds the
first 12 characters of the commit, so the comparison is by prefix. The pin should move together with
the VanillaBP adapter's pin, so that one engine release is known to carry both. Nothing enforces that: each
adapter has its own client and its own copies of the engine's files, and pins its own version (answer to question
14 of 2026-12-15).

*Until an engine release contains the branch `feature/process-engine-api-enablement` (since 2026-12-28), the pin
is a commit of that branch, and there is no published image for it.* A script builds the image from the commit
with the engine's own target (`make docker-build-local`) and tags it with the commit; developers and CI use the
same script, and CI caches the result. The adapter is not released in this state: a release needs an engine
release that its users can run (S11.2.2). The engine's branch has to be merged into its `main` and released
first.

### 7. Errors are classified by HTTP status, method and path, and only calls that are safe to repeat are repeated

The client turns an answer into one of: the job is gone, nothing waits for the message, the lock is lost,
permanent, unavailable, outcome unknown. Message texts change between engine releases; status, method and path are
part of the contract. The table is in [01-architecture.md, section 6](01-architecture.md).

A call is repeated only when two things hold: the engine could not be asked (`502`, `503`, `504`, no answer in
time, a broken connection), and a second execution does no harm:

| Repeated | Not repeated |
|---|---|
| reads; completing a job; failing a job with its delivery token; extending a lock; assigning; setting and deleting variables; deploying (with the limit of decision 28); evaluating a decision | starting an instance, by definition or at an element; publishing a message; advancing timers |

The calls on the right have no request id in the engine, and an engine node that could not be reached "may have
carried a mutation out all the same" (`callFailure` in `zenbpm/internal/cluster/node.go`). Repeating one could
start a second instance. The future fails with an exception that says the outcome is unknown, and the application
decides. The one exception is a connection that could not be opened: nothing was sent, so the call is repeated.

A `500` is never repeated. The engine answers it for faults that come back, for example an unknown element id at a
start. Repetition ends after `engine.command-retry-time`, and for a call about a job before its lock lapses.

*Reviewed 2026-12-28. The entry repeated every command on `500`, `502`, `503` and timeouts.*

## Service tasks

### 8. One stream per application, one subscription per job type, and no subscription without a job type

The application opens one `JobStream` with its client id. Each distinct `taskDescriptionKey` among the
`EXTERNAL` subscriptions is one engine subscription; several API subscriptions for the same key share it. When the
last of them is removed, the adapter unsubscribes the type. A subscription for `EXTERNAL` without a
`taskDescriptionKey` is refused with an `IllegalArgumentException` when it is registered, because the engine
cannot subscribe to all job types (G24). The client id must be unique among the instances of an application, since
the engine refuses a second stream with the same id.

The engine keeps one lock duration for each client and job type, and a later subscription replaces it. When the
API subscriptions of one type ask for different `workerLockDurationInMilliseconds`, the longest is sent.

`SubscribeForTaskCmd` asks adapters to accept the BPMN element id as a fallback for the key. This adapter does not
for `EXTERNAL`: the engine subscribes by job type only, and an element id would be a type that never receives
anything. The restriction `activityId` selects an element within a type.

A job type can be shared by service tasks and user tasks, because a user task may have its own `taskDefinition`.
An `EXTERNAL` subscription for a type listed in `user-tasks.job-types` is refused. When the stream still pushes a
job of element type `USER_TASK` without a listener event type, no handler sees it: it goes back as in decision 10,
with a warning that names the type. The job of an execution listener is delivered like a service task's.

Subscriptions come and go while jobs arrive. `InMemSubscriptionRepository` keeps them in a plain list, so the
adapter ships a repository of its own that is safe for concurrent use, and changes to the stream's subscriptions
are sent one after another. *Reviewed 2026-12-28.*

### 9. The adapter keeps a delivered job locked until the application completes or fails it, up to a maximum

In this API a handler may return long before the task is completed. The adapter therefore extends the lock of
every delivered job at half its lock time, from receipt until a completion command arrives. After
`service-tasks.max-lock-time` it stops, the lock lapses, the engine hands the job out again, and the adapter calls
the termination handler with reason `delete`. Without the maximum, a task the application forgot would stay
locked forever.

Every extension names the delivery token. Without it, an extension for an old delivery prolongs the lock of the
next one (tried: `200` without the token, `409` with it).

An accepted extension does not mean that the job still waits. The engine extends the lock of a job that was
terminated, because it asks only its table of locks (tried: after the instance was cancelled, five extensions were
answered `200`, and with a cap of one the next job had not come after ten seconds). So in each round the adapter also reads the job.
When it is no longer `active`, the adapter stops extending and calls the termination handler with reason
`delete`. A cancelled task is noticed within half a lock time, and its slot is free one lock time later at most
(G16, G26).

Tried on 2026-12-28 with a lock of three seconds: a job extended for twelve seconds was handed out once, a second
client waiting for the type did not get it, and it completed. *Reviewed 2026-12-28.*

### 10. Restrictions are matched in the adapter, and a job that matches no subscription is failed back with its retries unchanged

The engine filters by job type only. The adapter compares the other restrictions after it has the job. A job no
subscription accepts is returned with `POST /jobs/{key}/fail`, the same number of retries and a pause, so that
another worker can take it. The Camunda 8 adapter does the same. A restriction key outside the supported set makes
the subscription fail at registration, not at delivery.

The pause is one second for the first ten attempts and then doubles up to
`service-tasks.unmatched-max-backoff`, one minute by default. It is derived from the job's `attempt`, which every
failure raises, so it needs no memory and all application instances agree on it. A fixed second never ends: each
return is a write, an entry in the job's failure history and a line in the engine's log. Tried on 2026-12-28
with 500 jobs nobody accepted:

| Pause | Returns in the first 30 s | In the next 30 s | A new job of the type arrived after |
|---|---|---|---|
| always 1 s | 14,000 | 14,144, at nearly two CPU cores | 0.26 s |
| doubling from 1 s to 60 s | 2,500 | 505 | 0.17 s |
| as decided: 1 s ten times, then doubling to 60 s | 7,000 | 514 | 0.11 s |

Once the longest pause is reached, 500 such jobs cost about 500 returns a minute.

*Changed on 2026-12-30:* these pauses are now the longest ones, two seconds at first, and which whole second it is, from none on, is left to chance. That costs up to twice as many returns. The reason and
the measurements are in decision 10 of `DECISIONS.md`.

With two applications on one job type and a pause of one second, twenty jobs all reached the application that
accepted them within 5.4 seconds. The first ten attempts keep their short pause for this case:
no job needed more than five.

The request names the client id and the delivery token, like every failure the adapter sends. With neither, the
lock stands and the pause is ignored (tried: a job locked for six seconds came back after six instead of one).

Leaving such a job locked instead was tried and dropped: it holds a slot, and the engine hands the oldest job out
first, so with a cap of three only three of ten jobs were ever seen.

The price is visible in the engine: the job's `attempts` and `lastFailureMessage` show the returns. The adapter
warns once per job type, and the reference page advises a job type of its own for each application.
*Reviewed 2026-12-28.*

### 11. What a pushed job lacks is read once per process instance and cached

A `WaitingJob` names its instance but not the process definition (G12). The adapter reads
`GET /process-instances/{key}` once for each instance it meets and caches definition key, `bpmnProcessId`,
business key, process type and parent for the life of that instance in a bounded cache. The element instance key
is read from `GET /jobs/{key}` only when a subscription restricts on `executionId` or `activityInstanceId`.

### 12. `processInstanceId` in a task's meta is the instance the caller started, not the row of a sub-process

The engine keeps a sub-process and a multi-instance body as instance rows of their own (G13). The API requires
that the `processInstanceId` of a task equals the `instanceId` returned at start. The adapter walks
`parentProcessInstanceKey` from the job's row upwards while the row's type is `subprocess` or `multiInstance`,
and stops at the first `default` or `callActivity` row. A called process is an instance of its own, as on
Camunda 8. The walk uses the cache of decision 11.

### 13. A completion payload is sent with the completion only and reaches the process through the model's output mappings

The engine passes a completion's variables to the process only where an output mapping of the task names them
(G4), and it does so on purpose: an instance should hold only the variables a mapping names (question 5). The
adapter follows the engine. `completeTask` sends the payload with `POST /jobs/{key}/complete` and writes nothing
else: one call, atomic. A task without output mappings completes, and its payload does not reach the process; the
engine keeps it on the job as `outputVariables`. This holds for service tasks and user tasks alike, and there is
no property to change it.

The API promises that a completion payload reaches the process, so this is a deviation an application sees, and
a silent one: nothing fails. ZenBPM accepts the `zeebe` namespace, so a model drawn for Camunda 8 can deploy
unchanged and then lose its completion payloads. The adapter cannot see whether a task has output mappings.
Therefore this is the first entry of the deviations on the reference page, every example and test model declares
output mappings, and a test shows the behaviour. A model moved from another engine is to be adjusted to ZenBPM's
rules, and output mappings are part of that work.

`UpdatePayloadTaskCmd` (D20) is not a completion and still writes to the instance.

*Changed twice. This entry first made the adapter write the payload to the instance before every completion. On
2026-12-14 that became the default of a property, `completion.payload-propagation`. On 2026-12-28 the write and
the property were dropped on the recommendation of the ZenBPM team (answer to question 5).*

### 14. A BPMN error is a failure with an error code

`completeTaskByError` sends `POST /jobs/{key}/fail` with `errorCode`, the message and the payload as variables.
The engine routes the code to an error boundary event or an error event sub-process and raises an incident when
nothing catches it. The adapter does not check beforehand whether the model catches the code.

### 15. `failTask` sends the retries of the command, else leaves the count to the engine, and names its delivery

`FailTaskCmd.retryCount` and `retryBackoff` win when set. Without a count the request names none, and the engine
takes one off itself (tried: three became two). A backoff is sent only when the command or the property `service-tasks.retry-timeout-in-seconds` sets
one. The property has no default: without a backoff in the request the engine follows the `retryBackoff` policy of
the model, and a default of the adapter would replace every policy a modeller wrote. The engine takes whole
seconds, so a fraction is rounded up.

`errorDetails` is appended to the reason, since the engine has one message field. Every failure the adapter sends,
that of a throwing handler and that of a BPMN error included, names the client id and the `delivery_token` where
this application instance holds the delivery. The token makes a repeated failure harmless and releases the lock.

The engine's default of one retry (G14) means a job without `retries` in the model becomes an incident at its
first failure; the reference page says so and recommends setting retries in the model or `JOBS_DEFAULT_RETRIES` on
the engine.

*Reviewed 2026-12-28. The entry sent a backoff of five seconds with every failure.*

### 16. `payloadDescription` is applied in the adapter

The engine sends every variable of the scope with a job (G17). The adapter keeps all of them when
`payloadDescription` is `null`, none when it is empty, and the named ones otherwise, as the API defines.

A task of a multi-instance element is the exception: its job holds the item and the mapped inputs only (G30). The
adapter does not add the other variables of the process, because the model decides what a task gets.

## User tasks

### 17. User tasks are delivered by polling the job list, and the stream never subscribes a user-task type

Strategy `SCHEDULED`: at a fixed rate the adapter lists the active jobs of each configured user-task job type,
keeps those with element type `USER_TASK` and no listener event type, and compares them with the tasks it has
delivered.

| What a look finds | What the adapter does |
|---|---|
| a task its subscription has not received yet | delivers it with reason `create` |
| a delivered task whose assignee changed | delivers it with reason `assign` |
| a delivered task, unchanged | nothing |
| a delivered task that is not listed | reads the job by its key. Still `active`: nothing. `completed`: terminates with `complete`. Otherwise: terminates with `delete` |

A task that is missing from a list is not proof that it ended. The engine pages by position, so a task on page two
is skipped when one on page one completes between the two requests (`zenbpm/docs/reference/jobs.md`). The read by
key settles it, and it tells a completion elsewhere from a cancellation.

A task that has ended is not delivered again when a node that lags behind still lists it. The adapter remembers
its key until two complete looks no longer list it.

What was delivered is remembered for each task and subscription. A subscription created later, for example after
an unsubscription, receives the tasks that are already open, as the API promises. A handler that throws does not
stop the look; its task is offered again at later looks, with growing pauses.

A payload is not compared. The engine marks no change, and reading the variables of every open task at every look
would cost one request per task. So reason `update` comes only for changes made through this application instance
(G9).

The stream is not used: a subscription would hold a lock for as long as a person takes, and it would not report a
cancelled task (G9). Execution listeners were considered and do not help: a `start` listener runs before the task's
job exists, and none runs on cancellation. Strategy `CUSTOM` creates no delivery, as in the Camunda 8 adapter; a
subscription for a user task is still accepted, because a delivery of the application's own may serve it.

The handlers of user tasks run one after another on the poller's own thread, so that `create`, `assign` and the
termination of a task arrive in order. A handler that takes long delays the other user tasks; it does not affect
service tasks. Such a handler usually only stores the task.

Strategy `DISABLED` switches user-task delivery off, for an application without user tasks. The adapter does not
poll, and a subscription for a user task is refused with `UnsupportedOperationException` whose message names the
property, so that nothing waits for tasks that will never come. Completing and changing a user task by its id are
not affected: each is one call for one task and needs no polling. Added on 2026-12-28 (answer to question 4).

*Reviewed 2026-12-28. The entry took one absence as the end of a task and remembered deliveries by task only.*

### 18. A user task is identified by its job key, and its `taskDescriptionKey` is the element id

`taskId` is the job key as a string. A subscription's `taskDescriptionKey` is compared with the element id of the
task, as in the Camunda 8 adapter, and `null` matches every user task. The job types that count as user tasks are
configured, with the engine's default `user-task-type` as the default, because the job list cannot be filtered by
element type.

### 19. User tasks are completed, and ended with a BPMN error, through the job calls

`completeTask` completes the job with the payload, as decision 13 says. `completeTaskByError` fails the job
with the error code, which ZenBPM routes like any BPMN error. Before either call the adapter reads the job and
refuses a key that is not an active user task, so that a service task cannot be completed through the user-task
API by mistake.

### 20. A user task's assignee and payload can be changed; candidates and dates cannot

`AssignTaskCmd` calls `POST /jobs/{key}/assign`. `UpdatePayloadTaskCmd` and `DeletePayloadTaskCmd` change the
variables of the task's instance row, since the engine has no variables local to a task (G11). All other
commands (candidate users and groups, due and follow-up dates, `ClearPayloadTaskCmd`) throw
`UnsupportedOperationException`. A `CompositeModifyTaskCmd` is checked as a whole before the first call, so that
it either starts completely supported or does nothing. `UnassignTaskCmd` calls the same endpoint with an empty
assignee, which clears it; `api.yaml` documents that since #1008 (answer to question 3). The empty string is sent
rather than `null`, because an engine before that change refuses `null`. After a change
through this API the task is delivered again at the next look with reason `assign` or `update`.

Before any of these calls the adapter reads the job and refuses a key that is not an active user task, as in
decision 19. The engine itself would assign a service task's job.

The payload of a user task is the current variables of its instance row, plus those input variables of the job
whose names the instance does not have. The input variables alone would be stale: they are a copy of the whole
scope, taken when the task was created. The rule has two limits, both on the reference page (G11):

- An input mapping whose target has the name of a process variable is hidden by the process variable. Tried: with
  `amount` 100 in the instance and a mapping to twice that, the job holds 200 and the payload shows 100.
- A deleted variable would come back from the job's copy. The application instance that deleted it remembers the
  name until the task ends; another instance still shows the old value.

For a task of a multi-instance element the order is reversed: the job's input variables win. They hold the item of
this iteration and the mapped inputs only, while the row holds the variables of the whole body, so a process
variable named like the item would hide it. The row's `processType` tells the two cases apart.

Deleting a variable that does not exist is answered `404`. The adapter takes that as done, so that a command with
several names does not stop halfway.

*Reviewed 2026-12-28.*

### 21. A user task's meta holds what the engine exposes and nothing derived from the model

The meta carries the assignee, the task headers, the creation date and the process data of decision 11. The
engine lists a task without an assignee in two forms, an absent field and an empty string (question 3); for both
the meta has no assignee. It does
not carry candidate users or groups, dates, priority, a form key or a task name (G10). The adapter does not parse
the BPMN to fill them in: most are expressions it could not evaluate, and a value that is right for some models
and silently wrong for others is worse than an absent one. A form schema in the variable `ZEN_FORM` reaches the
application as part of the payload.

## Start, messages, signals

### 22. A start by definition starts the latest version and may carry a business key

`StartProcessByDefinitionCmd.definitionKey` is sent as `bpmnProcessId`. The restriction `businessKey` is sent as
the engine's business key. The restriction `processDefinitionKey` is accepted and ignored, as in the Camunda 8
adapter. The returned `instanceId` is the instance key.

The engine takes a business key only at a start by definition. A start at an element or by message with the
restriction `businessKey` is refused, because the key would be lost without an error and a subscription restricted
to it would never match.

A start can be answered with an instance in state `failed`, for example when its first step raised an incident. The
future completes, because the instance exists, and the adapter logs a warning. *Reviewed 2026-12-28.*

### 23. A start at an element looks up the latest definition first

The engine starts at chosen elements by definition key only (G19). The adapter reads the latest definition of the
`bpmnProcessId` and then calls `POST /modify/start-process-instance` with the element id. Between the two calls a
new version may be deployed; the instance then runs on the version that was latest at the first call. The answer
lacks the `bpmnProcessId`; the meta takes it from the command. An error does not prove that nothing started: when
the first step fails, the engine answers `404` or `500` although it stored the instance (G25), so the error text
says so.
`StartProcessByMessageAtElementCmd` is refused with `IllegalArgumentException`, as in the Camunda 8 adapter.

### 24. A start by message publishes without a correlation key and then looks the new instance up

*Replaced by decision 38 on 2026-12-28, before it was built: the engine's answer names the instance (#1006), and
simultaneous start messages are no longer lost (#1007).*

The engine's answer to a publication names no instance (G5). The adapter adds a variable
`zenbpmStartToken` with a random value to the payload, publishes, and then lists the instances created since just
before the publication until it finds the one that carries the token. The lookup is bounded by
`start-by-message.max-timeout-in-milliseconds`; when it finds no single instance, the future fails. With the
lookup turned off, `instanceId` is empty, as in the Camunda 8 adapter. Publications of one message name are sent
one after another within an application instance, because simultaneous start messages have lost starts
(G8). The token stays in the process as a variable, and a start event with output mappings would drop it; both
are reasons to ask the engine for the instance key (question 1). The token was accepted in the answer to question 15 on 2026-12-14.
The engine change is planned (answer to question 1 of 2026-12-14); this entry is replaced when the pin carries it.
The lost start is to be fixed in the engine as well (answer to question 8 of 2026-12-28); sending the publications
of one name one after another is dropped when the pin carries that fix.

### 38. A start by message returns the instance the engine's answer names

*Entered in [DECISIONS.md](../../DECISIONS.md) on 2026-12-30. An answer without an outcome is `ZenBpmException.OutcomeUnknown` there and a `404` is
`ZenBpmException.NotWaiting`, not the permanent errors this draft names.*

`StartProcessByMessageCmd` is sent as `POST /messages` without a correlation key. The answer carries
`processInstanceKey` and `outcome` (#1006), and the key becomes `instanceId`. The adapter adds no variable to the
payload, makes no second call and sends publications of one name in parallel, because the engine starts an
instance for each of them (#1007). The properties `start-by-message.*` of decision 24 do not exist.

Two answers with `201` started nothing the adapter can return, and both fail the future with a permanent error:

- `outcome` is `correlated`: no process begins with this message, and an instance that waits for it without a
  correlation key took it. The error names that instance.
- The body or the key is missing. Either a message for an event sub-process did not reach its instance, or the
  engine is older than the pin. The error says that the outcome is unknown, so that a caller does not simply repeat
  the message and start a second instance.

`404` is a permanent error as well. It has more than one cause: no process begins with the message; a receive task
that starts instances has its one active instance already; a new version of the process is being deployed at that
moment; or an instance was created and its first step failed (G25). The error text names the message and does not
guess the cause.

The meta holds `processInstanceId` only. The answer names no definition, and a second call for it is not made.

This replaces decision 24. The entry stands here, out of the order of numbers, beside the one it replaces.

### 25. A correlation that nothing waits for fails the future

*Entered in [DECISIONS.md](../../DECISIONS.md) on 2026-12-30 without the two exceptions this draft names: a `404` is `ZenBpmException.NotWaiting`, and a `201` without an outcome
`ZenBpmException.OutcomeUnknown`.*

`correlateMessage` publishes with the correlation key. `201` completes the future. `404` fails it with
`NoMatchingSubscriptionException`, after repeating for `correlation.retry-window` when that is set; the default
is no repetition. The adapter does not buffer messages. The restrictions `messageId` and `messageTTL` are not
supported (G6). The reference page warns that a key which matches nothing starts a new instance when a start
event of the same message name exists (G7).

`201` without an `outcome` fails the future with `MessageNotConsumedException`: the message was meant for an event
sub-process that did not take it. The retry window does not repeat it, because an engine older than the pin gives
the same answer to every message, also to one that was taken; the exception text names both causes.

A `404` does not always mean that nothing took the message. When the instance took it and the next step failed with
a not-found error, the answer is `404` as well (G25; tried with a call activity to a process that is not deployed).
The exception text says so. The retry window publishes again after a `404`, so it can deliver a second message in
that case; the property's description warns of it.

Since #1006 the answer tells this case apart: when its `outcome` is
`started`, the adapter writes a warning that names the message and the new instance, and completes the future. It
does not fail it, because the instance runs already and a caller that repeats the command would start another.

### 26. The signal API exists and refuses every call

*Entered in [DECISIONS.md](../../DECISIONS.md) on 2026-12-30. The text of the exception says what is missing and does not name the gap.*

The starter registers a `SignalApi` bean, because applications and the testing runtime inject one.
`sendSignal` returns a future failed with `UnsupportedOperationException` that names gap 1. Emulating signals
with messages was considered and dropped: a signal reaches every waiting instance and needs no key, and a message
reaches one. Signals are not planned in ZenBPM (answer to question 7 of 2026-12-14), so the refusal is the
lasting behaviour.

### 27. A tenant is accepted and silently ignored

The engine has no tenants (G2). `tenantId` and `withoutTenantId` are in every supported set, so that an
application written for several engines, which passes a tenant on every call, runs unchanged. The adapter does
nothing with the value: it is not sent to the engine, a subscription restricted to a tenant receives every
task, a `DeployBundleCommand` with a tenant is deployed for everybody, and no error or warning is written. Task
meta and `DeploymentInformation` carry no tenant. One case is still refused: a subscription that names both
restrictions, which contradict each other. `AbstractTaskSubscriptionApiImpl` of the API checks that.

The price is that nothing separates tenants. An application that passes different tenants shares definitions,
instances and tasks among them and is not told. The reference page says so.

*Changed on 2026-12-28: this entry first refused a tenant on every command and subscription. The adapter owner
chose to ignore it silently (answer to question 16).*

## Deployment and decisions

### 28. A bundle is deployed resource by resource, and its key lists the definition keys

Resources ending in `.bpmn` go to `POST /process-definitions`, those ending in `.dmn` to
`POST /dmn-resource-definitions`, in the order given; any other resource is refused before the first call. The
engine has no deployment entity (G18), so `deploymentKey` is the list of definition keys, comma separated, and
`deploymentTime` is `null`. A failure in the middle leaves the earlier resources deployed; repeating the bundle
is safe, since the engine answers an unchanged resource with its existing key.

That holds only while nothing else was deployed in between. A definition without a version tag that is sent again
after a newer one becomes the latest version once more. Two releases of an application that both deploy at startup
can therefore switch the latest version back and forth during a rolling update. The reference page recommends
version tags. *Reviewed 2026-12-28.*

### 29. A decision is evaluated at its latest version unless a version tag is given

`decisionRef` is the decision id. The restriction `processDefinitionVersionTag` selects `bindingType: versionTag`
and is sent as `versionTag`; without it the latest version is evaluated.

The result is not shaped as on Camunda 8, so its mapping is written for ZenBPM:

- A table whose single output has a name answers an object with one entry, where Camunda 8 answers the value.
  `asType` with a scalar type takes the value of that entry; `asMap` returns the object.
- A table whose single output has no name, and a literal expression, answer the bare value. `asType` converts it;
  `asMap` fails, as the API says.
- A `RULE ORDER` table, and a `COLLECT` table without an aggregation, answer a list, also for one matching rule. With a
  named output its entries are objects, `[{"discount":10},{"discount":2.5}]`, and without a name bare values. `asList`
  returns one output per entry, and the rules above hold for each entry. A list without entries is an empty list.
- When no rule of a single-hit table matches, the result is `null`: `asType` and `asMap` return `null`, `asList` an
  empty list. `asList` on any other result that is no list fails.
- Only the `decisionOutput` at the top of the answer is read. An engine older than the pin answers `500` for lists
  and bare values (G27).
- The hit policies `PRIORITY` and `OUTPUT ORDER` are refused by the engine.

*Reviewed 2026-12-28. The entry mapped the result as the Camunda 8 adapter does. Extended on 2026-12-29, when the pin
moved to the engine that answers lists and bare values (#1011).*

## Runtime

### 30. Spring Boot is the first runtime; delivery starts at `RUNNING` and stops at `STOPPING`

The starter builds on `process-engine-api-lifecycle-spring-boot`. Subscriptions are registered at
`SUBSCRIPTION_REGISTRATION`; the stream opens and the first look is scheduled at `RUNNING`; both stop at
`STOPPING`. The adapter is active only when `dev.bpm-crafters.process-api.adapter.zenbpm.enabled` is set. The
prefix follows the other adapters so that an application changes one word to change engines; the answer to question
12 settled it on 2026-12-14.

The engine drops a client's locks the moment its stream ends and hands the jobs to another client at once. So at
`STOPPING` the adapter first unsubscribes every type, waits up to `service-tasks.shutdown-grace` for handlers that
still run, and closes the stream last. A handler that throws after the stop began is not reported as a failure: the
cause is the shutdown, and with one attempt it would be an incident. A job that still waits for a handler thread is
not started. An unsubscription alone keeps the locks (`unsubscribeClient` in
`zenbpm/internal/cluster/jobmanager/server.go`), so a running handler can still complete its task.
*Reviewed 2026-12-28.*

A Quarkus extension comes later (epic 13) and must not be made harder: core and client use no Spring type.

*Entered in [DECISIONS.md](../../DECISIONS.md) on 2026-12-30, where the stop also waits for commands under way. Decisions 47 and 48 there are new: what the starter adds to an application, and the wait for the engine with the health.*

### 31. Variables are JSON through Jackson, and the engine's number handling is documented, not hidden

Payloads are written and read with the application's `ObjectMapper` when one is present. The engine keeps numbers
as 64-bit floats (G21); the adapter does not wrap large integers in strings on its own, because the model's
expressions would then see strings.

*Entered in [DECISIONS.md](../../DECISIONS.md). With the starter the application's mapper is the `JsonMapper` of Jackson 3 first, and the `ObjectMapper` of Jackson 2 after it.*

### 32. Log messages carry ids of the form `PROCESS-ENGINE-ZENBPM-nnn`

As in the Camunda 8 adapter. An id is never reused for another message.

### 33. Tests run against the real engine in Testcontainers, and there is no mock engine

Behaviour of the engine is what this adapter adapts; a mock would encode guesses about it. Unit tests mock the
client. Everything that claims engine behaviour runs against the pinned image. The contract suites run in
`zenbpm-testing`; a suite or scenario the engine cannot carry is excluded with a reference to its gap, never
silently.

A contract scenario may leave its task open, and the next one selects a task without naming an instance. So a test
context remembers the instances started through it, selects tasks among them only, and cancels those still active
when it closes. One engine per test JVM is then enough. *Reviewed 2026-12-28.*

The test engine runs in the engine's test mode (`CLUSTER_ENGINE_TEST_MODE=true`), and `timePasses(duration)` calls
`POST /system/v1/timers/advance` (#1009). The call lives in the testing module only: neither the client's
production classes nor the starter can reach it. It takes whole seconds, so the duration is rounded up, and a
zero duration makes no call and a negative one is refused. The call is never repeated (D7). It moves the timers of every instance on the engine, since `timePasses` names none;
tests that use it must not run beside other tests with timers on the same engine.

*Entered in [DECISIONS.md](../../DECISIONS.md), with the testing module as it is built since 2026-12-30. Decision 49 there is new: what a process test sees of an instance, and that the test itself looks for user tasks.*

### 34. The adapter does not authenticate, and it can be pointed at a proxy that does

The engine checks no credentials (G3). The adapter accepts an `https` REST address, TLS for gRPC, and fixed
headers on every call, which is enough for a reverse proxy with a static token. OAuth client flows are not built
until the engine or a common proxy setup needs them.

### 39. Handlers, engine commands and lock extensions run on separate threads

A handler may wait for its own completion: `process-engine-worker` calls `completeTask(...).get()` inside the
handler, and so do the examples of the API. On one bounded pool, as many such handlers as threads would wait for
completions queued behind them, and the lock extensions would wait there too. Nothing would ever move again.

| Work | Runs on |
|---|---|
| handler calls, enrichment and matching | a pool of `service-tasks.handler-threads`, with a queue |
| commands and reads for the API | an executor of their own, which never runs a handler |
| lock extensions and the read beside them | a scheduler and an executor of their own |

The engine's cap counts per job type and per partition leader, so more jobs can arrive than there are handler
threads. They wait in the queue, and their locks are extended from the moment of receipt.

*Added by the review of 2026-12-28.*

### 40. A delivery is identified by its token, and a repeat for the same application instance is adopted

`taskId` is the job key, and one job can be delivered several times. Inside the adapter each delivery is known by
its `delivery_token`. The answer to an extension or a failure of an old delivery never ends the current one: a
`409` closes only the delivery it was sent for. `SubscriptionRepository` knows task ids only, so the adapter keeps
the open deliveries itself and deactivates a subscription only for the current token.

When the stream breaks or the engine restarts, the engine hands every open job out again at once, not when its
lock would have lapsed (tried). If such a job comes back to the application instance that still holds it, with the
same `attempt`, the adapter takes over the new token and lock and does not call the handler again: the work is
still in hand. In any other case, a different `attempt` or another instance, it is a new delivery, and the old one
is terminated with `delete`. A delivery closed by the maximum of decision 9 is no longer open and is not adopted.

`completeTask` carries a task id and no token, and the engine accepts a completion from anybody. A late completion
of an old delivery therefore completes the task (tried). The adapter cannot prevent that across application
instances; handlers must be safe to repeat (G15). *Added by the review of 2026-12-28.*

### 41. A preflight check is refused, and a synchronous command runs on the caller's thread

Commands carry an `ExecutionMode`. `PREFLIGHT_CHECK` asks whether a command would work. The engine has no such
question, and running the command instead would start an instance or complete a task, so the adapter refuses it with
`UnsupportedOperationException` before any call. `SYNC` runs the command on the calling thread and returns a
completed future. `DEFAULT` and `ASYNC` use the command executor of decision 39. *Added by the review of
2026-12-28.*

### 42. The cap of a job type is raised by its tasks that are open after their handler returned

The engine counts a locked job against `max_active_jobs` until the task is completed (G16). In this API a task may
stay open long after its handler returned. With a fixed cap of 32, the 32nd such task would stop its job type, and
after the lock maximum of decision 9 the engine would hand out the same old tasks first.

So the adapter subscribes the type again with `service-tasks.max-active-jobs` plus the number of its open tasks
whose handler has returned, and lowers the number when they end. The configured number then limits the jobs that run
or wait for a thread. Tried: with a cap of two and two open tasks the third did not come; after a second
subscription with a cap of four, two more came at once, and the locks already held stayed valid. Changes are
collected for a short moment, so that a burst of tasks does not send a subscription each.

The Camunda client frees a job's slot when its handler returns, so an application moved from Camunda 8 is used to
this. The VanillaBP adapter does the same (its decision 37). The price is that one application instance can collect
many open tasks. The engine lowers a cap above its own maximum, 1000 by default; the adapter warns once when it
asks for more. *Added by the review of 2026-12-28.*

## Project

### 35. The decision log is binding, gaps carry evidence, and a claim about behaviour names its test

Carried over from the VanillaBP adapter: code may cite only `see decision N in the repository's DECISIONS.md`;
a decision is replaced only after asking the owners; every gap row names the engine source it rests on and the
test that measured the adapter's behaviour; documentation that states a behaviour names the test that holds it.

### 36. The adapter is licensed under Apache-2.0, the copies of the engine's interface files included

The structure and parts of the code are ported from the Apache-2.0 Camunda 8 adapter, and the API's ecosystem is
Apache-2.0 throughout. The client ported from the MIT-licensed VanillaBP adapter is pbinitiative's own code and
can be relicensed by its owners. Settled by the answer to question 9 on 2026-12-14.

The copies of `api.yaml` and `zenbpm.proto` (D4), and the classes generated from the proto, are Apache-2.0 as
well, so that the adapter has one licence. In the engine's repository the two files are under the AGPL or the
enterprise licence, and an application that links the generated classes must not have to ask whether the AGPL
reaches it. Only the Process Builders Initiative, which holds the rights to the engine, can grant another
licence. It ships the same two files as MIT in the VanillaBP adapter (its decision 76, confirmed by the
maintainers) and in `zenbpm-java-client`; Apache-2.0 for them is new with this adapter and is written nowhere
else yet. Each copy names its origin and its licence in its first lines, and a `NOTICE` file that travels in every
published jar says where the two files come from and that the Initiative distributes them here under Apache-2.0.
Listing the two files in the engine's `LICENSING.md`, with Apache-2.0 named, stays recommended, so that the
engine's repository says the same.

*Changed on 2026-12-14: this entry first kept the copies under MIT, as the VanillaBP adapter does. The adapter
owner chose Apache-2.0 for them the same day (answers to questions 9 and 17).*

### 37. The build has its own root POM and no parent

The bpm-crafters adapters inherit `dev.bpm-crafters.maven.parent:maven-parent`, which carries the Kotlin setup and
that organisation's release configuration. This adapter is released by pbinitiative, so its root POM copies the
Kotlin, JaCoCo and dependency-management setup and inherits nothing: the release configuration is its own, and
upgrades arrive on its own schedule. Settled by the answer to question 10 on 2026-12-14.
