# 02. Design decisions (draft)

This is the draft of the future `DECISIONS.md`. An entry moves into the repository's log when the first story
relies on it. Numbers are given once and never reused. An entry that is replaced stays, with a note that names its
successor.

Three entries record what the user decided on 2026-12-13: Kotlin (1), the ported client (4), Spring Boot first
(30). The rest are proposals of this plan. Entries that wait for an answer say so and name the question in
[../open-questions.md](../open-questions.md).

G*n* points to [03-deviations-and-gaps.md](03-deviations-and-gaps.md).

## Foundation

### 1. The adapter is written in Kotlin for JVM 17 and built with Maven

Every bpm-crafters adapter is Kotlin on JVM 17, and the Process Engine API itself targets JVM 17. Following them
lets the structure of the Camunda 8 adapter be ported class by class and keeps the adapter usable wherever the
API is. Code style follows the Camunda 8 adapter: two-space indentation, constructor injection, private top-level
loggers. The build compiles on JDK 17 and is also run on JDK 21 in CI.

### 2. The artifacts live under `org.pbinitiative.zenbpm`, and no package starts with `dev.bpmcrafters`

The adapter is published by pbinitiative, which owns the `org.pbinitiative.zenbpm` namespace on Maven Central.
Artifacts are named `process-engine-adapter-zenbpm-<module>`, after the bpm-crafters pattern. Packages start with
`org.pbinitiative.zenbpm.processengineapi.adapter`. A package under `dev.bpmcrafters` would claim a namespace that
belongs to another organisation and could collide with a later bpm-crafters module. Settled by the answer to question 11 on 2026-12-14.

### 3. The modules are client, core, Spring Boot starter, testing, shared test fixtures, BOM and examples

This is the layout of the Camunda 8 adapter plus one module for the engine client. Engine translation belongs in
core, bean wiring and properties in the starter, the `ProcessTestInitializer` in testing. The client has a module
of its own because it knows the engine and nothing of the Process Engine API: core translates, the client only
talks to ZenBPM, and a later Quarkus extension uses it as it is. It is not meant to become a library shared with
the VanillaBP adapter (answer to question 14 of 2026-12-15).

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

### 7. Errors are classified by HTTP status, method and path, never by message text

The client turns an answer into one of: the job is gone, nothing waits for the message, the lock is lost,
permanent, repeatable. A repeatable command is repeated within a configured time; the others fail the future at
once with an exception that names the class. Message texts change between engine releases; status, method and
path are part of the contract. The table is in [01-architecture.md, section 6](01-architecture.md).

## Service tasks

### 8. One stream per application, one subscription per job type, and no subscription without a job type

The application opens one `JobStream` with its client id. Each distinct `taskDescriptionKey` among the
`EXTERNAL` subscriptions is one engine subscription; several API subscriptions for the same key share it. When the
last of them is removed, the adapter unsubscribes the type. A subscription for `EXTERNAL` without a
`taskDescriptionKey` is refused with an `IllegalArgumentException` when it is registered, because the engine
cannot subscribe to all job types (G24). The client id must be unique among the instances of an application, since
the engine refuses a second stream with the same id.

### 9. The adapter keeps a delivered job locked until the application completes or fails it, up to a maximum

In this API a handler may return long before the task is completed. The adapter therefore extends the lock of
every delivered job at half its lock time, from delivery until a completion command arrives. After
`service-tasks.max-lock-time` it stops, the lock lapses, the engine hands the job out again, and the adapter calls
the termination handler with reason `delete`. Without the maximum, a task the application forgot would stay
locked forever and hold a slot of the active-job cap (G16).

### 10. Restrictions are matched in the adapter, and a job that matches no subscription is failed back with its retries unchanged

The engine filters by job type only. The adapter compares the other restrictions after it has the job. A job no
subscription accepts is returned with `POST /jobs/{key}/fail`, the same number of retries, and a backoff of one
second, so that another worker can take it. The Camunda 8 adapter does the same. A restriction key outside the
supported set makes the subscription fail at registration, not at delivery.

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

### 15. `failTask` sends the retries of the command, else one less than the job had, with a backoff and the delivery token

`FailTaskCmd.retryCount` and `retryBackoff` win when set. Otherwise the adapter sends the job's remaining retries
minus one and the configured backoff. `errorDetails` is appended to the reason, since the engine has one message
field. Every failure carries the job's `delivery_token`, which makes a repeated failure harmless. The engine's
default of one retry (G14) means a job without `retries` in the model becomes an incident at its first failure;
the reference page says so and recommends setting retries in the model or `JOBS_DEFAULT_RETRIES` on the engine.

### 16. `payloadDescription` is applied in the adapter

The engine sends every variable of the scope with a job (G17). The adapter keeps all of them when
`payloadDescription` is `null`, none when it is empty, and the named ones otherwise, as the API defines.

## User tasks

### 17. User tasks are delivered by polling the job list, and the stream never subscribes a user-task type

Strategy `SCHEDULED`: at a fixed rate the adapter lists the active jobs of each configured user-task job type,
keeps those with element type `USER_TASK` and no listener event type, and compares them with the tasks it has
delivered. A new task is delivered with reason `create`. A delivered task whose assignee changed is delivered
with reason `assign`. A delivered task that is no longer in the list is terminated with reason `delete`. An
unchanged task is not delivered again. The stream is not used: a subscription would hold a lock for as long as a
person takes, and it would not report a cancelled task (G9). Execution listeners were considered and do not help:
a `start` listener runs before the task's job exists, and none runs on cancellation. Strategy `CUSTOM` creates no
delivery, as in the Camunda 8 adapter; a subscription for a user task is still accepted, because a delivery of the
application's own may serve it.

Strategy `DISABLED` switches user-task delivery off, for an application without user tasks. The adapter does not
poll, and a subscription for a user task is refused with `UnsupportedOperationException` whose message names the
property, so that nothing waits for tasks that will never come. Completing and changing a user task by its id are
not affected: each is one call for one task and needs no polling. Added on 2026-12-28 (answer to question 4).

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

### 23. A start at an element looks up the latest definition first

The engine starts at chosen elements by definition key only (G19). The adapter reads the latest definition of the
`bpmnProcessId` and then calls `POST /modify/start-process-instance` with the element id. Between the two calls a
new version may be deployed; the instance then runs on the version that was latest at the first call.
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

`StartProcessByMessageCmd` is sent as `POST /messages` without a correlation key. The answer carries
`processInstanceKey` and `outcome` (#1006), and the key becomes `instanceId`. The adapter adds no variable to the
payload, makes no second call and sends publications of one name in parallel, because the engine starts an
instance for each of them (#1007). The properties `start-by-message.*` of decision 24 do not exist.

Two answers with `201` started nothing the adapter can return, and both fail the future with a permanent error:

- `outcome` is `correlated`: no process begins with this message, and an instance that waits for it without a
  correlation key took it. The error names that instance.
- The body or the key is missing: the engine is older than the pin. The error says that the message was accepted,
  so that a caller does not simply repeat it and start a second instance.

`404` is a permanent error as well. It has more than one cause: no process begins with the message; a receive task
that starts instances has its one active instance already; or a new version of the process is being deployed at
that moment. The error text names the message and does not guess the cause.

This replaces decision 24. The entry stands here, out of the order of numbers, beside the one it replaces.

### 25. A correlation that nothing waits for fails the future

`correlateMessage` publishes with the correlation key. `201` completes the future. `404` fails it with
`NoMatchingSubscriptionException`, after repeating for `correlation.retry-window` when that is set; the default
is no repetition. The adapter does not buffer messages. The restrictions `messageId` and `messageTTL` are not
supported (G6). The reference page warns that a key which matches nothing starts a new instance when a start
event of the same message name exists (G7). Since #1006 the answer tells this case apart: when its `outcome` is
`started`, the adapter writes a warning that names the message and the new instance, and completes the future. It
does not fail it, because the instance runs already and a caller that repeats the command would start another.

### 26. The signal API exists and refuses every call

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
meta and `DeploymentInformation` carry no tenant.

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

### 29. A decision is evaluated at its latest version unless a version tag is given

`decisionRef` is the decision id. The restriction `processDefinitionVersionTag` selects `bindingType: versionTag`;
without it the latest version is evaluated. The result is mapped to `DecisionEvaluationResult` as in the Camunda 8
adapter.

## Runtime

### 30. Spring Boot is the first runtime; delivery starts at `RUNNING` and stops at `STOPPING`

The starter builds on `process-engine-api-lifecycle-spring-boot`. Subscriptions are registered at
`SUBSCRIPTION_REGISTRATION`; the stream opens and the first look is scheduled at `RUNNING`; both stop at
`STOPPING`. The adapter is active only when `dev.bpm-crafters.process-api.adapter.zenbpm.enabled` is set. The
prefix follows the other adapters so that an application changes one word to change engines; the answer to question 12 settled it on 2026-12-14. A
Quarkus extension comes later (epic 13) and must not be made harder: core and client use no Spring type.

### 31. Variables are JSON through Jackson, and the engine's number handling is documented, not hidden

Payloads are written and read with the application's `ObjectMapper` when one is present. The engine keeps numbers
as 64-bit floats (G21); the adapter does not wrap large integers in strings on its own, because the model's
expressions would then see strings.

### 32. Log messages carry ids of the form `PROCESS-ENGINE-ZENBPM-nnn`

As in the Camunda 8 adapter. An id is never reused for another message.

### 33. Tests run against the real engine in Testcontainers, and there is no mock engine

Behaviour of the engine is what this adapter adapts; a mock would encode guesses about it. Unit tests mock the
client. Everything that claims engine behaviour runs against the pinned image. The contract suites run in
`zenbpm-testing`; a suite or scenario the engine cannot carry is excluded with a reference to its gap, never
silently.

The test engine runs in the engine's test mode (`CLUSTER_ENGINE_TEST_MODE=true`), and `timePasses(duration)` calls
`POST /system/v1/timers/advance` (#1009). The call lives in the testing module only: neither the client's
production classes nor the starter can reach it. It takes whole seconds, so the duration is rounded up, and a
zero duration makes no call. It moves the timers of every instance on the engine, since `timePasses` names none;
tests that use it must not run beside other tests with timers on the same engine.

### 34. The adapter does not authenticate, and it can be pointed at a proxy that does

The engine checks no credentials (G3). The adapter accepts an `https` REST address, TLS for gRPC, and fixed
headers on every call, which is enough for a reverse proxy with a static token. OAuth client flows are not built
until the engine or a common proxy setup needs them.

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
