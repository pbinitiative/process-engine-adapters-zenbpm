# Decisions

The decisions several places in this repository rely on. The code cites them as
`see decision N in the repository's DECISIONS.md`.

- The numbers were handed out by the draft of the plan, [docs/architecture/02-design-decisions.md](docs/architecture/02-design-decisions.md).
  An entry moves here under its number with the first story that relies on it, so numbers are missing here until then.
- A new decision takes the number after the highest one in use, here or in the draft. A number is never reused.
- An entry that no longer holds is not edited away. It stays, with a line that names its successor.

## Foundation

### 1. The adapter is written in Kotlin for JVM 17 and built with Maven

*The JVM is superseded by 45 on 2026-12-29: every module runs on Java 21. Entry 43, which replaced it in part before, is superseded too. The rest holds.*

The Process Engine API itself targets JVM 17. Kotlin lets the structure of the Camunda 8 adapter be ported class by
class. Code style follows that adapter: two-space indentation, constructor injection, private top-level loggers.

### 2. The artifacts live under `org.pbinitiative.zenbpm`, and no package starts with `dev.bpmcrafters`

The adapter is published by pbinitiative, which owns the `org.pbinitiative.zenbpm` namespace on Maven Central.
Artifacts are named `process-engine-adapter-zenbpm-<module>`, after the bpm-crafters pattern. Packages start with
`org.pbinitiative.zenbpm.processengineapi.adapter`. A package under `dev.bpmcrafters` would claim a namespace that
belongs to another organisation and could collide with a later bpm-crafters module.

### 3. The modules are client, core, Spring Boot starter, testing, test container, shared test fixtures, BOM and examples

This is the layout of the Camunda 8 adapter plus two modules. Engine translation belongs in core, bean wiring and
properties in the starter, the `ProcessTestInitializer` in testing. The examples come with the example application;
there is no module for them yet.

*Since 2026-12-31 there is: `examples/java-common-fixture` and `examples/java-zenbpm`, in a Maven profile that is active unless `-DskipExamples` is given. They are not published and not in the BOM. Their packages start with `org.pbinitiative.zenbpm.example`.*

*Since 2026-12-31 the BOM names the versions of the Process Engine API the adapter was built with as well, those of its lifecycle and of `process-engine-api-testing` included, so that an application names one version, the BOM's. It names nothing else. It used to hand on the
dependency management of the root POM, with which an application that imported it in front of Spring Boot's got other versions of JUnit and Kotlin than its Spring Boot has. `bin/check-published.py` holds the BOM to that, and `bin/run-quickstart.sh` builds an application with it.*

The client has a module of its own because it knows the engine and nothing of the Process Engine API: core
translates, the client only talks to ZenBPM, and a later Quarkus extension uses it as it is. It is not a library
shared with the VanillaBP adapter.

The engine container has a module of its own because the client and core test against it, and the testing module,
which publishes it to applications, depends on core. Inside the testing module it would close a circle that Maven
refuses.

### 4. The engine client is ported from the VanillaBP adapter and written against pinned copies of the engine's contract

The client is a hand-written REST client on `java.net.http.HttpClient`
with Jackson, and gRPC stubs generated from `zenbpm.proto` for the stream. The VanillaBP adapter's client is tested against
the engine release by release and carries its reconnect, keepalive and error handling; a fresh client would have to learn the
same lessons again. The official `zenbpm-java-client` is not used: its stream sends no client id and extends no locks, and it
brings OkHttp and Gson. Two copies of the client now exist in pbinitiative, and that is intended: each adapter keeps its own.

`api.yaml` and `zenbpm.proto` are copied from the engine at the pinned commit. The comment lines at their beginning say from
which, and the proto has one line more than the engine's, `option java_package`. Two checks hold them:

- `bin/check-engine-copies.sh` compares them with the engine's files on GitHub. It needs the network, so it is a step of CI
  in the required check `build`, and not a part of the Maven build. Run it by hand after touching a copy.
- `EnginePinConventionTest` holds the commit and image they name to the root POM, in every build.

### 6. Each adapter release is tested against one engine release, pinned by image digest

The root POM names the engine in `zenbpm.commit`, `zenbpm.image` and `zenbpm.version`. A released adapter states the
engine release it was tested with and promises nothing for newer ones. When an application starts, the adapter
reads `GET /system/status`, logs the engine's version and commit, and warns when the commit is not the tested one. The build writes the
tested commit into the jar of the client. An engine that does not say which one it is gets a warning as well; nothing of this keeps an application from starting.

What identifies an engine is the commit and not the version, because an engine built from a branch reports the version of the last release.
`git.commitId` holds the first 12 characters of the commit, so the beginnings are compared. Fewer than seven characters prove nothing and count as
another commit. `ZenBpmEngineContainerIT` holds the engine the tests meet to the pin that way, and `ZenBpmEngineWaitTest` and `ZenBpmEngineWaitIT` hold the warning.

The pin should move together with the VanillaBP adapter's pin, so that one engine release is known to carry both. Nothing
enforces that: each adapter has its own client and pins its own version.

*Until an engine release contains the branch `feature/process-engine-api-enablement`, the pin is a commit of that branch,
and there is no published image for it.* `bin/build-engine-image.sh` builds the image from the commit with the engine's own
target and tags it `zenbpm:<first 12 characters of the commit>`. Developers and CI use the same script, and CI caches the
result by the commit. The adapter is not released in this state: a release needs an engine release that its users can run,
and pins that one by tag and digest.

### 33. Tests run against the real engine in Testcontainers, and there is no mock engine

Behaviour of the engine is what this adapter adapts; a mock would encode guesses about it. Unit tests mock the client.
Everything that claims engine behaviour runs against the pinned image. Without Docker those tests fail. They are not
skipped, because a build that skipped them would look like one that proved something; `SourceFileConventionsTest` refuses the
switch of Testcontainers that would skip them.

`ZenBpmEngineContainer` starts the engine, once per test JVM for all tests that take `shared()`. Nothing cleans it, so each
test uses ids of its own. A test that stops the engine or cuts its connection takes a container of its own and puts a
`TcpRelay` in front of it, because a restarted container gets new ports (`EngineRestartIT`).

The engine runs in its test mode (`CLUSTER_ENGINE_TEST_MODE=true`), in which `POST /system/v1/timers/advance` is allowed.

**The testing module moves timers, and nothing else does.** `timePasses(duration)` of `zenbpm-testing` makes that call. Neither the client nor the starter can: a test that reaches the call by mistake is a nuisance, an application that does is a
defect. The call takes whole seconds, so the duration is rounded up; a zero duration makes no call and a negative one is refused. It is never repeated, because it would move the timers twice, and when its answer is lost the text says that they may have
moved. It has a minute, since it answers only when the engine has done the work that follows. It moves the timers of every instance on the engine and of every process that begins with one (gap 20), so it must not run beside other tests on
the same engine: `timePasses` and JUnit's parallel execution do not go together. The instances of the test come to rest first (decision 49), since a timer they reach a moment later would wait its full time. An engine the test did not start has to be declared to run in test mode (`zenbpm.test-mode`); otherwise `supportsTimeTravel()` is `false` and no call is made.

*Considered and not taken:* the call can be limited to one instance, and could be made for each instance of the test. Timers that start a process would never fire then, and the timers of several instances would not fire in the order of their dates.

**One engine for a test JVM, and a context for each test** (`ZenBpmProcessTestContext`). The first test starts the container, and all share it, one container per image. Each context is an application instance with a client id, a client and deliveries of
its own. It remembers the instances started through it, and when it closes it cancels them, because a contract scenario may leave its task open, and the next one selects a task without naming an instance. The engine takes sub-processes and called instances
along. They are cancelled last, after the handlers and commands have ended or were given up after five seconds each, so that an instance whose start was under way is known by then. A cancellation that fails is a warning and no failure of the test: it would hide
why the test failed. **What stays:** an instance that a timer or a correlated message started, since nobody tells the context; one whose start failed although the engine has stored it (gap 25); and one whose start was given up. A process that begins with an endless
cycle starts another instance each time the timers are moved, for as long as the engine runs.

**The settings are those of the annotation** and of its property providers. A system property is none: a test would then run on another engine than the one it names, and nothing in it would tell. A setting that begins with `zenbpm.` and is unknown is refused; any other
key is left alone, because a provider may hand over the properties of a whole application.

**The contract suites** run on the shared engine as well, and once more in `ContractRepetitionIT`, with their scenarios in either order. A scenario the engine cannot carry is skipped with its reason and never silently: `bin/list-skipped-tests.py` names every skipped test in the summary of the CI job, and fails for
one it does not know. So does a test that begins to be skipped by itself. There is one exclusion, the scenario about signals (gap 1).

*Decided by the pipeline on 2026-12-30 in the owners' place, where the draft says less: the order at the end and its five seconds, the settings, and that an engine which already runs has to be declared to be in test mode.*

`ZenBpmProcessTestContextIT`, `TestEngineCallsTest`, `SettlingApisTest` and `ZenBpmProcessTestSettingsTest` hold this.

### 35. The decision log is binding, gaps carry evidence, and a claim about behaviour names its test

Carried over from the VanillaBP adapter. Code cites a decision only in the form
`see decision N in the repository's DECISIONS.md`, and `CitationConventionTest` fails the build on another form, on an entry that
does not exist, and on a gap, story, epic, question or issue cited in a source file. A decision is replaced only after asking the owners.
Every row of [GAPS.md](GAPS.md) names the engine source it rests on and the test that measured the adapter's behaviour.
Documentation that states a behaviour names the test that holds it.

### 36. The adapter is licensed under Apache-2.0, the copies of the engine's interface files included

The structure and parts of the code are ported from the Apache-2.0 Camunda 8 adapter, and the API's ecosystem is
Apache-2.0 throughout. What is ported from the MIT-licensed VanillaBP adapter is pbinitiative's own code and is
relicensed here by its owner. Some files there are adapted from the Apache-2.0 `vanillabp/camunda8-adapter`; their ports
keep that origin and its copyright. Each Kotlin and Java file says in its header where it comes from, and the build
fails on one without such a header (`SourceFileConventionsTest`).

The copies of `api.yaml` and `zenbpm.proto`, and the classes generated from the proto, are Apache-2.0 as well, so that
the adapter has one licence. In the engine's repository the two files are under the AGPL or the enterprise licence, and
an application that links the generated classes must not have to ask whether the AGPL reaches it. Only the Process
Builders Initiative, which holds the rights to the engine, can grant another licence. It ships the same two files as MIT
in the VanillaBP adapter and in `zenbpm-java-client`; Apache-2.0 for them is new with this adapter. Each copy names its
origin and its licence in its first lines.

`LICENSE` and `NOTICE` are in `META-INF` of every jar and sources jar. The build reads both jars of each module and fails
where one of the files is missing.

*Since 2026-12-31 a published module has a javadoc jar as well, with both files in it, and the build that makes it checks that one too (decision 52).*

### 37. The build has its own root POM and no parent

The bpm-crafters adapters inherit `dev.bpm-crafters.maven.parent:maven-parent`, which carries the Kotlin setup and
that organisation's release configuration. This adapter is released by pbinitiative, so its root POM copies what it
needs of the Kotlin, JaCoCo and dependency-management setup and inherits nothing: the release configuration is its
own, and upgrades arrive on its own schedule.

Three things differ from that parent on purpose. The root POM declares no `<dependencies>`, because they would become
dependencies of every published artifact. Failsafe's `verify` goal is bound, so a failing `*IT` fails the build. The
compiler plugin `spring` is on in the starter only, and `no-arg` nowhere.

*Since 2026-12-31 the root POM is a matter of this build alone: it is not published. The flatten plugin writes the POM of each published artifact so that it needs no parent, with the version of every dependency and without the tests (`bin/check-published.py`). The release configuration is that of decision 52.*

### 52. A release is named `YYYY.MM.N` and goes to Maven Central, from a tag and through a reviewer; snapshots of `main` go to GitHub Packages

**The name.** Two digits for the month, no zero in front of the number, and the tag is the bare version. The adapters of bpm-crafters are named that way, and an application that uses several engines finds one scheme. It says when a release was made and nothing about what changed, so the notes have to say what an application has to do. The
repository of the Camunda 8 adapter has both `2026.11.1` and `2026.11.01`, so the form is checked.

**The snapshot** `revision` in the root POM names the lowest version the next release can have. Whoever released moves it to the next number. The tag gives the version of the release and overrides it, so nobody has to move it with the calendar.

**One place for releases, another one for snapshots.** Maven Central is open to everybody, and GitHub Packages asks for a token even to read, so a release goes to Maven Central alone. The root POM names a repository for snapshots and none for releases, so that Maven has nowhere to upload a release to.

**The build cannot publish, and the job that publishes cannot build.** The one runs every plugin and the tests and has no secret. The other one has the signing key, runs no Maven, and signs exactly what was staged. Between them stands a person, because nothing on Maven Central can be taken back.

**What a release refuses** is in [docs/releasing.md](docs/releasing.md). Its dry run fails also when a check does not refuse although it should: before the first release these refusals are the only thing that shows that the checks work.

**The javadoc jar** Maven Central asks for is written by Dokka, with `-Djavadoc`, which the scripts that stage or publish give. It takes up to seven seconds for each module, so other builds do without. `LICENSE` and `NOTICE` are in it as decision 36 asks.

*Decided by the pipeline on 2026-12-31 in the owners' place. The steps and most of the script are those of the VanillaBP adapter (its decisions 65, 66 and 75), whose versions are `v<major>.<minor>.<patch>`.* `ReleaseScriptTest`, `ReleaseWorkflowTest` and `PublishedArtifactsTest` hold this. No release has been made yet.

### 43. The client, the core and the test container run on JVM 17; the starter, the testing module and the examples need JVM 21

*Superseded by 45 on 2026-12-29: every module runs on Java 21.*

*Decided by the pipeline on 2026-12-29 in the owners' place; question 19 in `docs/open-questions.md` puts it to them.
Replaces the part of decision 1 that has every module on JVM 17.*

bpm-crafters moved to Java 21 in November 2026. `process-engine-api` and `process-engine-api-impl` 1.8 are compiled
for Java 17, but `process-engine-api-lifecycle-spring-boot` 2026.11.2 and `process-engine-api-testing` 2026.11.1, the
versions the Camunda 8 adapter uses, are compiled for Java 21. A JVM 17 ends with `UnsupportedClassVersionError` when
it loads them. The last versions for Java 17 are no way out: they were built against version 1.7 of the API, that
lifecycle carries copies of classes that are in the API since 1.8, and that testing library lacks a scenario of the
contract.

So each module runs on the oldest JVM its dependencies allow, which `jvm.version` in its POM names:

| JVM | Modules |
|---|---|
| 17 | `zenbpm-client`, `zenbpm-core`, `zenbpm-test-container`, the modules that are not published |
| 21 | `zenbpm-spring-boot-starter`, `zenbpm-testing`, the examples |

`jvm.version` sets the bytecode, hides the JDK API that is newer, and is the newest bytecode a dependency may have; the
build fails on any of the three. The modules that need 21 are in a Maven profile that a JDK 21 or newer activates.

**A build on JDK 17 therefore proves nothing about the starter and the testing module.** CI runs the same command on
both: the check `build` on JDK 17, and `build on Java 21`, which is the one that builds everything.

Keeping the client and core on 17 costs little and leaves them usable without the starter, also for a Quarkus
extension.

### 45. Every module runs on Java 21

*Decided by the maintainer on 2026-12-29, as the answer to question 19 in `docs/open-questions.md`. Replaces 43 and the JVM part of 1.*

The client, the core and the test container move to 21 as well, so that the adapter has one Java version: one promise to its users,
one job in CI that builds everything, and no build that silently leaves modules out. bpm-crafters compiles its Camunda 8
adapter and its lifecycle, testing and worker libraries for 21 as well. An application on Java 17 cannot use the adapter, also not the client or the core alone.

`jvm.version` in the root POM is the only place that names the version. It sets the bytecode, hides the JDK API that is newer, is the
newest bytecode a dependency may have, and is the oldest JDK that builds the adapter; an older one is refused with a message that names
the JDK needed. The required check `build` runs on JDK 21.

## Runtime

### 5. The stream delivers, and REST does everything else

Jobs arrive on the stream (`ZenBpmJobStream`). Completion, failure and lock extension go over REST, although the stream offers them too.
A REST call answers with a status the error classification can read, and it does not depend on the stream being connected at that
moment: a task can be completed while the stream reconnects. This is VanillaBP adapter decision 9, kept. The stream has no method that
sends anything but subscriptions, and `ZenBpmJobStreamTest` holds what those are.

### 7. Errors are classified by HTTP status, method and path, and only calls that are safe to repeat are repeated

The client turns an answer into one of: the job is gone, nothing waits for the message, the lock is lost, permanent, unavailable,
outcome unknown (the subclasses of `ZenBpmException`). Message texts change between engine releases; status, method and path are part of
the contract. The table is in [the architecture, section 6](docs/architecture/01-architecture.md).

A call is repeated only when two things hold: the engine could not be asked (`502`, `503`, `504`, no answer in time, a broken
connection), and a second execution does no harm:

| Repeated | Not repeated |
|---|---|
| reads; completing a job; failing a job with its delivery token; extending a lock; assigning; setting and deleting variables; deploying (decision 28 names the one case where a repetition does something); evaluating a decision | starting an instance, by definition or at an element; publishing a message; failing a job without its delivery token; advancing timers |

The calls on the right have no request id in the engine, and an engine node that could not be reached "may have carried a mutation out
all the same" (`callFailure` in `zenbpm/internal/cluster/node.go`). Repeating one could start a second instance or spend a second
attempt. It fails with an exception that says the outcome is unknown, and the application decides. The one exception is a connection that
could not be opened: nothing was sent, so the call is repeated.

An application can ask for one repetition that may do harm: the window in which a correlation that nothing waits for is published again (decision 25).

A `500` is never repeated. The engine answers it for faults that come back, for example an unknown element id at a start. Repetition
ends after a time the application configures, 30 seconds unless it says otherwise, and for a call about a job before its lock lapses.
Both are looked at again when a pause is over. The end of the lock is counted from the receipt of the job, because the time the engine
names is on the engine's clock.

`ZenBpmErrorsTest` holds the class and the repetition of every call, `ZenBpmErrorsIT` what the engine really answers, and
`ZenBpmCommandRetryTest` the limits.

### 31. Variables are JSON through Jackson, and the engine's number handling is documented, not hidden

Payloads are written and read with the application's mapper when it has one, through a `VariablesConverter` (decision 44). In Spring Boot the first of these counts:

1. a `VariablesConverter` bean;
2. the one `JsonMapper` bean of Jackson 3, which Spring Boot 4 gives an application, with everything `spring.jackson.*` sets;
3. the one `ObjectMapper` bean of Jackson 2;
4. a plain mapper of Jackson 2, the client's own. It is also taken when there are several mappers and none is primary.

The converter for Jackson 3 is `Jackson3VariablesConverter` in the starter, and Jackson 3 is an optional dependency there. Both converters pass the same tests. **What an application gets still depends on its Jackson,** because the adapter changes no
setting of a mapper:

| | Jackson 3 by itself | Jackson 2 by itself |
|---|---|---|
| a `LocalDate` or `Instant` | written as an ISO text | refused with an `IllegalArgumentException`, until the mapper has the module for `java.time` |
| an enum with a `toString` of its own | written with `toString` | written with its name |
| a date that is read as a `LocalDate`, in the result of a decision | read from an ISO text | refused, until the mapper has that module |
| a `null` or an empty text that is read as a number of a primitive type | refused | 0; the adapter keeps a result that is `null` itself from it (decision 29) |
| a property the class does not have | left out | refused |
| a text of a variable that is read | up to the limit of Jackson, 100 million characters since 3.1 | up to 20 million characters; any length with the client's own mapper |

*The order and the second converter were decided by the pipeline on 2026-12-30 in the owners' place.* `ZenBpmAutoConfigurationTest` and `VariablesConvertersTest` hold this.

The engine keeps numbers as 64-bit floats, so a whole number above 2^53 comes back rounded (gap 21); the adapter does not wrap large
integers in strings on its own, because the model's expressions would then see strings.

A Kotlin data class needs a mapper with `jackson-module-kotlin`. Spring Boot adds the module when it is on the class path, and the adapter does not bring it.

### 32. Log messages carry ids of the form `PROCESS-ENGINE-ZENBPM-nnn`

As in the Camunda 8 adapter. An id is never reused for another message, also not after its message is gone. Each module has a range
of its own, named in [AGENTS.md](AGENTS.md), so that two branches do not take the same id for two modules. `LogMessageConventionTest`
fails the build on a message without an id, on an id used twice and on one from another module's range.

### 34. The adapter does not authenticate, and it can be pointed at a proxy that does

The engine checks no credentials. The adapter accepts an `https` REST address, TLS for gRPC, and fixed headers on every call, which is
enough for a reverse proxy with a static token. OAuth client flows are not built until the engine or a common proxy setup needs them.

The values of the headers are secrets, so no text of the client holds one. That includes what a proxy says about a header it refused: the
value, and what follows a scheme such as `Bearer`, is taken out of every text the client quotes. A value of fewer than four characters is
taken for no secret, since it would be found in any text. An address with a user in it is refused and not quoted
(`ZenBpmClientConfigurationTest`, `ZenBpmErrorsTest`, `ZenBpmJobStreamReconnectTest`). A header the client cannot send is refused when the
configuration is made and not by the first call.

That an `https` address and a stream without plaintext begin with a TLS handshake is tested (`ZenBpmRestClientTest`,
`ZenBpmJobStreamTest`). A whole call over TLS is not: the client trusts what the JVM trusts, and no test changes that.

### 44. The client's own JSON is Jackson 2 and cannot be configured, and the application's variables go through an interface

*Decided by the pipeline on 2026-12-29 in the owners' place; no question was open for it.*

Two kinds of JSON meet in one request. The format around the variables is the engine's: a naming strategy or a `NON_NULL` of the
application must not reach it. The variables are the application's, and decision 31 wants its mapper for them. In a Spring Boot 4
application that mapper is usually one of Jackson 3, while Quarkus has Jackson 2.

- `EngineJson` writes the requests and reads the answers with a mapper of the client's own, on Jackson 2. Quarkus uses that one,
  Spring Boot 4 manages it beside its own Jackson 3, and the Camunda 8 adapter and the VanillaBP adapter use it.
- `VariablesConverter` turns a map into JSON, JSON into a map, and one JSON value into a type that is asked for, which is what the result of a decision needs (decision 29). It is all an application's mapper has to do with. An
  application's own converter has to write all three: a default that goes through the map would lose digits. A value that cannot be read is not quoted, neither in the text of the failure nor in a cause. One that cannot be written fails with
  what Jackson says as the cause, since nobody would find the getter that failed without it. The client
  brings `JacksonVariablesConverter` for Jackson 2; one for Jackson 3 is a class of a few lines. A variable that is `null` is sent
  whatever the mapper is told, because the engine tells it from a variable that is missing. `JacksonVariablesConverterTest` holds that.

The answers are read through annotated constructors and without `jackson-module-kotlin`, which would bring `kotlin-reflect` into every
application. Variables are turned into a map when somebody asks for them, so one the converter cannot read keeps neither the rest of its row nor the other rows of the page away. A field the contract promises and an answer lacks makes the answer unreadable, and so does an empty place in a list, and an enum value the adapter does not
know becomes `UNKNOWN`, so that one row does not take its page with it (`EngineJsonTest`). The starter does bring `kotlin-reflect`, because Spring needs it to
use the default values of a Kotlin class, and nothing else in a Java application has it. The client and the core stay without.

**Versions.** Jackson, gRPC and protobuf are compiled against in the versions the starter's Spring Boot manages, `2.21.4`, `1.80.0` and
`4.34.2`, and not in newer ones. An application's platform decides which versions it gets; Quarkus has newer ones. Protobuf refuses to
run classes generated by a `protoc` that is newer than the runtime, so the VanillaBP adapter's newer versions would have failed on
this adapter's own starter.

### 39. Handlers, engine commands and lock extensions run on separate threads

A handler may wait for its own completion: `process-engine-worker` calls `completeTask(...).get()` inside the
handler, and so do the examples of the API. On one bounded pool, as many such handlers as threads would wait for
completions queued behind them, and the lock extensions would wait there too. Nothing would ever move again.

| Work | Runs on |
|---|---|
| commands and reads for the API | an executor of their own, which never runs a handler |
| handler calls, enrichment and matching; reading the variables | a pool of `service-tasks.handler-threads`, with a queue; `SubscribingServiceTaskDelivery` owns it |
| failures and hand-backs the delivery sends, and termination handlers | a virtual thread each, so that an engine that is away holds no handler thread |
| the looks for user tasks, with their reads, the handlers of user tasks, and the termination handlers of what a look finds | the thread that calls `PullUserTaskDelivery.refresh()`, one look at a time (decision 17) |
| lock extensions and the read beside them | a virtual thread for each job and round, begun by one timer thread that never waits itself; `SubscribingServiceTaskDelivery` owns the timer |

**The executor of the commands is passed in and never makes one command wait for another.** `EngineCommands` takes it as a constructor
parameter, and whoever creates it ends it; the adapter keeps none of its own, since that would be static state. What an application adds to
a future, as with `thenApply`, may run on the thread that completed it, so on this executor, and may wait for a second command. On a bounded pool such
callbacks could hold every thread. One virtual thread per command (`Executors.newVirtualThreadPerTaskExecutor()`) has no such limit, and
is what the starter passes in (decision 47). `EngineCommandsTest` holds it ("a callback may wait for a command of its own").

A command blocks its thread while it waits for the engine and in the pauses of a repetition. On a virtual thread that costs nothing: tried on
JDK 21 with 14 processors, 1000 calls that each took a second ended together after 1.2 seconds, and neither the JDK's HTTP client nor the pauses
pinned a carrier thread (`jdk.tracePinnedThreads`).

The engine's cap counts per job type and per partition leader, so more jobs can arrive than there are handler threads. They wait in the queue, and their locks are extended from the moment of receipt.

A small fixed pool for the extensions was planned and would not do: an engine that does not answer holds each call for up to ten seconds, and a few of those would let every other lock lapse.
`ServiceTaskLockIT` holds it with forty tasks and a connection that swallows everything ("locks outlive an engine that does not answer for a while").

### 41. A preflight check is refused, a synchronous command runs on the caller's thread, and what is wrong with a command is thrown

*What it says of payload suppliers is superseded by 51 on 2026-12-31 for the commands that end a task: their supplier is asked on the caller's thread, and what it throws is thrown. The rest holds.*

*The first part was planned; how a refusal arrives was decided by the pipeline on 2026-12-29 in the owners' place.*

Commands carry an `ExecutionMode`, and `EngineCommands` handles it for every API:

| Mode | What happens |
|---|---|
| `DEFAULT`, `ASYNC` | the command runs on the executor of decision 39 |
| `SYNC` | it runs on the calling thread, and the future is complete when the call returns |
| `PREFLIGHT_CHECK` | `UnsupportedOperationException`, before anything is read or sent. It asks whether a command would work. The engine has no such question, and running the command instead would start an instance or complete a task. |

**No command of version 1.8 of the API can name another mode than `DEFAULT`:** `executionMode()` is a default method, and the commands are
final classes without such a parameter. The other modes are handled for the version that lets a command name one. Until then the tests have to
give a command its mode.

**A failure arrives in one of two ways, and not in both.** The Camunda 8 adapter mixes them; there an unsupported restriction fails the
future, and an unknown command is thrown.

- What is wrong with the command itself is thrown by the call: its mode, an empty bundle, a resource that cannot be deployed or read, a
  restriction, a command the adapter does not support. Nothing was sent then. It is an `IllegalArgumentException`, as `require` and the
  API's `ensureSupported` throw it, or an `UnsupportedOperationException` for something the engine cannot do at all. The one exception is a signal,
  which fails its future (decision 26).
- What happens after that fails the future, an `Error` and a payload supplier that throws included. The supplier is asked once, on the thread of the
  command and before the first call, so a repetition sends the same payload. The future holds the exception itself in every mode: `get()`
  wraps it in an `ExecutionException` and `join()` in a `CompletionException`, and a callback added to the future sees it as it is.

**A command that is cancelled before it begins does nothing,** as with `supplyAsync` in the Camunda 8 adapter. Once it has begun, cancelling its future
does not end it: a call that was sent cannot be taken back, and its repetitions go on. The window of a correlation is no repetition of that kind, since
each attempt is a new message, so it ends when the future is done (decision 25).

`EngineCommandsTest` holds this section.

### 51. The payload that ends a task is asked for on the caller's thread, and what its supplier throws is thrown

*Decided by the pipeline on 2026-12-31 in the owners' place. It supersedes a sentence each in 13 and 41.*

`completeTask` and `completeTaskByError`, of service tasks and of user tasks, ask their `PayloadSupplier` before they return, on the thread that called them. What it throws is thrown by the call: nothing was sent, no command is under way for the task, and the caller can
end the task another way.

The example application of the Camunda 8 adapter relies on it. Its handlers do their work inside the supplier, do not look at the future, and catch what the work throws to end the task with a BPMN error or a failure. The Camunda 8 adapter asks on the caller's thread, so that works there. With the supplier
on the thread of the command the exception ended in a future nobody looked at: the task stayed open, its lock was kept, and nothing was logged. The API leaves the thread open, and the adapter for Camunda 7 asks on that of its executor.

- The supplier is asked once, also when the call to the engine is repeated.
- It runs before the command begins for the task. Behind that, one that throws would leave a command that never ends, and a handler's own failure would wait for it.
- **The command belongs to the delivery that was open when the call was made** (decision 40), however long the supplier works. When the job was delivered anew meanwhile, an error is sent in the name of the old delivery, and the engine refuses it. Otherwise it would end the next attempt with what came of the last
  one. A completion names no delivery, and the engine takes it from anybody (decision 40). So it also ends the delivery that is open by then, which is told `complete`.
- The map it returns is copied, so a caller may change its own afterwards. The values in it are not copied.
- **What happens later still fails the future only,** a value that cannot be written as JSON and a refusal of the engine included. A handler that does not look at the future does not learn of them.
- The other commands ask on the thread of the command, as 41 says. In the Camunda 8 adapter a start and a correlation do so too.

`ZenBpmServiceTaskCompletionApiImplTest`, `ZenBpmUserTaskCompletionApiImplTest` and `ServiceTaskFailureIT` ("a handler that works in the payload supplier can end the task by what that throws"; "an error whose work outlasts the delivery does not end the next one") hold this.

### 47. The starter adds the adapter's beans to an application and changes nothing else in it

*Decided by the pipeline on 2026-12-30 in the owners' place.*

**Names.** The API beans are named as in the Camunda 8 starter, with `zenbpm-` in place of `c8-`: `zenbpm-start-process-api`, `zenbpm-correlation-api`, `zenbpm-signal-api`, `zenbpm-deploy-api`, `zenbpm-evaluate-decision-api`, `zenbpm-service-task-completion`, `zenbpm-user-task-completion` and
`zenbpm-user-task-modification`. The subscription API is `zenbpm-task-subscription-api`; there it is called `c8-task-completion-api`, which looks like a slip.

**Every bean gives way to one of the same type.** So a second adapter in the application would take the place of this one's APIs, whatever its names. Two of them do not work anyway: the lifecycle asks for the one `TaskSubscriptionApi`.

**No bean has a general type.** Spring Boot leaves out its `applicationTaskExecutor` when it finds an `Executor`, and a `JsonMapper` or `TaskScheduler` of the adapter would serve the application as well. So the executor of the commands is inside `ZenBpmEngineConnection`, and the
types of all beans are the adapter's or the API's.

**Observers and listeners.** Every `TaskExecutionObserver` bean is told of what happens to tasks, in the order of `@Order`. The completion APIs are made with them, so an observer that wants to complete tasks has to ask for the API later, with an `ObjectProvider` or `@Lazy`; without
that Spring reports the circle and does not start. Every `TaskSubscriptionListener` bean hears of the subscriptions, so a delivery of the application's own under `CUSTOM` needs nothing else.

**The commands end with the context.** The lifecycle stops before the web server, and requests that are still served then send commands. So the executor and the client end with their beans, in this order: no further command is taken, the ones under way have five seconds, the rest are
interrupted, and then the client is closed. A correlation with an open window (decision 25), or a command that is repeated because the engine is away, would hold the end for much longer.

`ZenBpmAutoConfigurationTest`, `ZenBpmEngineConnectionTest` and `TaskObserversIT` hold this.

## Deployment and start

### 28. A bundle is deployed resource by resource, and its key lists the definition keys

Resources ending in `.bpmn`, in upper or lower case, go to `POST /process-definitions`, and those ending in `.dmn` to `POST /dmn-resource-definitions`,
in the order given. Any other resource is refused before the first call. The engine has no deployment entity (gap 18), so `deploymentKey` is the list of
definition keys, comma separated and one for each file, and `deploymentTime` is `null`.

**The adapter does not reorder a bundle.** An instance that reaches a business rule task before its decision is deployed fails there, so a DMN file belongs in front of the
process that asks its decisions (`DeploymentApiIT`, "an instance that asks a decision nobody has deployed yet fails, ...").

All streams are read before `deploy` returns, on the caller's thread: a repetition needs the bytes a second time, and a caller may close its
streams as soon as it has the future. The adapter does not close them.

A failure in the middle leaves the earlier resources deployed, and the text of the exception names them and the resource that failed. It says of
that one that it was not deployed only when the engine refused the first attempt. After a repetition it says that it may be, since an attempt
whose answer was lost may have deployed it. Repeating
the bundle, with streams that are open again, is safe, since the engine answers an unchanged resource with its existing key.

**That holds only while nothing else was deployed in between.** A process without a version tag that is sent again after a newer one becomes
the latest version once more; one with a tag keeps its key and its place (`DeploymentApiIT`, "an older version ..."). Two releases of an
application that both deploy at startup can therefore switch the latest version back and forth during a rolling update. The reference page
will recommend version tags.

**For DMN files it holds less.** A version tag does not keep one in its place: an older file that is sent again is the latest one once more, tag or not ("an older DMN file ..."). *Until E09 this entry spoke of processes only, since DMN files were refused.* So two releases switch
what is evaluated at the latest version. An evaluation that names the tag gets the content of that tag, unless somebody deployed other content under it.

And two DMN files need two ids for their `definitions`. The engine takes files with one id for versions of one file and compares a file with the latest of them only. Both can be evaluated all the same, but each deployment of such a bundle adds a version of both ("two DMN files with one id ...").

**A DMN file that is deployed several times at the same moment** can be stored more than once, with the same content, and an answer can name a key that the engine does not have (gap 39). What is evaluated is right whichever wins, and no command of the API takes such a key. The adapter does nothing about it: a second deployment to learn the
key could put an older file on top.

The client's own repetition (decision 7) has the same limit, and the normal time of 30 seconds. It is not rare: the engine itself tries for up to
15 seconds to reach a leader (`deployRetryFor` in `zenbpm/internal/cluster/node.go`), longer than the client waits for an answer, so during an
election a deployment is usually sent more than once. The repetition finds the version the first request left and adds none ("a deployment
whose answer is lost is repeated, and there is one version"). Only when somebody else deployed a newer version of the same process within those seconds does it put
the older one on top again, and a process only without a version tag. A shorter time would make that rarer and give up on elections, so there is none.

A `500` can leave a definition behind too: a second process that begins with a message somebody else holds is stored and can be started by definition,
but its message does not reach it (gap 35). The text "may be deployed all the same" is right for it. Deploying it again helps as soon as nobody holds the
message any more, and is needed then: the engine does not make up for it by itself.

### 46. A file with more than one process is refused

*Decided by the pipeline on 2026-12-29 in the owners' place; no question was open for it.*

The engine keeps one process per file (gap 32), and it does not say so when there are more: it answers `201`, takes the id of the last process, and
puts the elements of all of them into it. An instance of that one then starts at the start events of every process in the file, and the
others cannot be started. Models with two pools are common, and Camunda 8 deploys both, so an application moved from there would run into this
without any error.

So the adapter reads each file before the first call and refuses the bundle when a process with elements is followed by another process. The error names
the file and its processes. Each process has to go into a file of its own. `isExecutable` does not count, because the engine does not look
at it. An empty process in front of the last one, as a modeler writes the pool of a partner, is accepted; behind it, it would give the model
its id. One thing of it can show: the engine keeps the attributes the last process does not have, so a process without a name is
listed under the name of the pool. It would take the id in the same way, and an application could start the process as its partner, so a last
process without an id is refused when another one stands in front of it.

The file is read with the parser of the JDK, without its document type and external entities. **A file that is not well-formed is refused as well.** The
engine is more lenient: it takes one with a line break in front of the XML declaration or with text behind the root element, and merges the
processes in it like those of any other. A check that let through what it cannot read would miss exactly these. A file in another encoding than
UTF-8 is refused too, and so is one that declares another encoding or another version of XML than 1.0, whatever its bytes are; the engine answers `400` to it, which would come after the files in front of it were deployed. `BpmnProcessesTest`, `DeploymentApiImplTest` and `DeploymentApiIT` hold this. Which DMN files are refused says decision 50.

### 29. A decision is evaluated at its latest version unless a version tag is given

`decisionRef` is the id of the decision. Without a restriction its latest version is evaluated, whichever DMN file has it. The restriction `processDefinitionVersionTag` selects the latest version that has this tag; one without a text is refused, since the engine would take it for
"without a tag". A tenant is ignored (decision 27).

**An evaluation is repeated** when its answer is lost (decision 7). It changes nothing but the engine's history, which then has a row more (`EvaluateDecisionApiIT`, "an evaluation whose answer is lost is repeated, ...").

**The result has the engine's shape and not that of Camunda 8:**

| Decision | The engine answers | `asType` | `asMap` | `asList` |
|---|---|---|---|---|
| table, one output with a name | `{"discount":20}` | the value of the output, 20 | the object | fails |
| table, several outputs | `{"discount":20,"reason":"high"}` | the object as a class | the object | fails |
| table, one output without a name | `20` | the value | fails, unless the value is an object | fails, unless it is a list |
| `RULE ORDER`, and `COLLECT` without an aggregation | a list, also for one rule or none | the whole list | fails | one output for each rule, each like those above |
| `COLLECT` with an aggregation | like a table with one output | the value | the object, if the output has a name | fails |
| literal expression, context | the value | the value | the object, if it is one | the list, if it is one |
| no rule matches | `null`; for an aggregation `{"discount":null}`, for `COUNT` `{"discount":0}` | `null`, or the 0 | `null`, or the object | an empty list for `null`, else fails |

"Fails" is an `IllegalStateException` that names the decision, the shape of its result and the type, and not a word of the value, which is the application's data and would get into a log. That holds for what a deserializer of the application throws as well.

**A failed evaluation can hold the application's data.** The engine quotes all variables when an expression cannot be evaluated (gap 45), and the exception passes its text on, as that of every call does (decision 7). It is the only place that says what is wrong with the model. The text comes in many forms, so cutting the
variables out would be a guess that stops working without anybody noticing. The KDoc warns, and the reference page will. *Decided by the pipeline on 2026-12-31 in the owners' place, after two reviews had asked.*

**An object with one value is taken apart only when it is the named output of a table.** A literal expression that returns `{"only":5}`, and a table whose output has no name and that value, look the same. There the object is what the model returns, and an application that asks for a class gets it filled. The answer tells the cases apart: it has the type of
the decision and the names of the outputs of the rules that matched. When no rule matched it names none, and an object is then the result of an aggregation. *The draft took every object with one entry apart; changed on 2026-12-30, because such an object could not have been read as a class at all.*
A decision that only returns the result of a table it requires is a literal expression, so its `asType` gets the object; `asMap` has the value.

**`null` is no result, for every type.** `Double::class.java` is the primitive type in Kotlin, and Jackson 2 makes 0 of a `null` for it: "no discount" would be a discount of 0. So the adapter looks before it asks a mapper.

**The value goes from the engine's text into the type that is asked for**, through the application's converter (decision 31) and without a stop at a map or a `Double`. What nearly fits is the mapper's affair: both Jacksons read 10.5 as the `Int` 10.

**`meta`** has `decisionDefinitionId`, `decisionDefinitionName`, `decisionRequirementsId`, `decisionRequirementsKey` and `decisionInstanceKey`, named as other adapters name them, for the decision that was asked for. The version in the answer is left out: it counts the DMN file, and not the decision ("the engine takes an empty version tag ..., and tells the version of the file").

**A dot in `decisionRef`.** At the latest version `a.b` is the decision `b` of the file whose `definitions` have the id `a`. That is passed on, since two files may have a decision of one id. So a decision with a dot in its own id is found with a version tag only (gap 43), and the exception says so.

What the engine cannot evaluate fails the future: the hit policies `PRIORITY` and `OUTPUT ORDER`, and the other cases of gap 40. **One case does not fail:** a decision that calls a business knowledge model returns `null` (gap 44), which looks like "no rule matched". *The draft said that the engine refuses the two policies; it deploys them.*

`DecisionEvaluationResultImplTest`, `EvaluateDecisionApiImplTest` and `EvaluateDecisionApiIT` hold this, and `DecisionsIT` in an application with Jackson 3.

### 50. A DMN file is refused when nobody could evaluate its decisions, or when evaluating one would end the engine

*Decided by the pipeline on 2026-12-30 in the owners' place; no question was open for it.*

The engine takes nearly every XML file as DMN and answers `201` (gap 40). The application would hear of a mistake only when it evaluates, or never. So the adapter reads a DMN file as it reads a BPMN file (decision 46) and refuses the bundle before the first call when the file

- is not well-formed, or not UTF-8. The engine keeps what is in the first root element and drops what follows;
- has no decision with an id, like a BPMN file under the wrong name. Nobody could evaluate anything of it. A decision without an id beside others is accepted: the others work;
- has two decisions with one id. The engine evaluates the first one always;
- has decisions that require their own results, directly or through each other. **Evaluating one ends the engine's process** (gap 41), and the client would repeat the evaluation, because a broken connection does no harm as a rule (decision 7). With several nodes it would probably reach the next one; that was not tried.

A decision is what the engine takes for one: a child of the root element with that local name, whatever its namespace, and what it requires are the `requiredDecision` elements in its `informationRequirement` elements.

**Nothing else is checked:** not the hit policies, not the FEEL expressions, not whether a required decision is there. Such a check would be a second engine that goes stale with the first change of the real one, and only the decision itself is affected. Gap 40 says what cannot be evaluated. A business knowledge model is not refused either, although the engine leaves it out without an error (gap 44): modelers also draw one as a note, and a file with such a note works.

`DmnDecisionsTest`, `DeploymentApiImplTest` and `DeploymentApiIT` ("the engine takes DMN files of which nobody can evaluate anything, ..."; "the engine takes a decision that requires itself ...") hold this.

### 22. A start by definition starts the latest version and may carry a business key

`StartProcessByDefinitionCmd.definitionKey` is sent as `bpmnProcessId`. The restriction `businessKey` is sent as the engine's business key. The
restriction `processDefinitionKey` is accepted and ignored, as in the Camunda 8 adapter. The returned `instanceId` is the instance key, and
the meta holds `processDefinitionId` (the key of the definition), `processDefinitionKey` (the `bpmnProcessId`) and `processInstanceId`.

The engine takes a business key only at a start by definition (gap 29). A start at an element with the restriction `businessKey` is refused,
because the key would be lost without an error and a subscription restricted to it would never match. The same holds for a start by message.

`processDefinitionKey` is less harmless at a start by message, where the command names no process: a caller may mean "start this one", and the engine
starts whichever process holds the message (decision 38). It is accepted all the same, as in the Camunda 8 adapter, and the reference page is to say
that it selects nothing.

A start can be answered with an instance in state `failed`, for example when its first step raised an incident. The future completes, because
the instance exists, and the adapter logs a warning that names the instance and the process, and none of the application's data.

Not every failed instance is answered like that. When the first step calls a process whose versions are all archived, the engine stores the instance
and answers `409`, as it does for an archived process it did not start. A `500` can come after the instance was stored as well. For these two the text
of the exception says that an instance may exist (gap 25). A `404` is only answered when nothing was started. `StartProcessApiIT` and
`StartProcessApiImplTest` hold this.

### 23. A start at an element looks up the latest definition first

The engine starts at chosen elements by definition key only (gap 19). The adapter reads the latest definition of the `bpmnProcessId` and
then starts at the element. When a new version is deployed between the two calls, the instance runs on the version that was the latest at
the first one. The answer to the start lacks the `bpmnProcessId`, so the meta takes it from the command.

A node of the engine may not have seen yet what was deployed a moment ago (gap 23). When it knows no version of the process at all, the
adapter asks again for two seconds. Only a start of a process that does not exist pays for that. When the node knows an older version, the
adapter cannot tell and starts that one. A process that is not found fails the future with `ZenBpmException.Permanent`, the class a start by
definition of an unknown process has.

An error does not prove that nothing was started: the engine answers `404`, `409` or `500` when it stored the instance and the next step failed,
and the same when it started nothing (gap 25). It names no instance. For these three the text of the exception says that an instance may
exist; its class, its status and what the engine said stay. A `400` is answered before an instance is created, and a lookup that failed
started nothing, so they are passed on as they are.

`StartProcessByMessageAtElementCmd` is refused with `IllegalArgumentException`, as in the Camunda 8 adapter.

`StartProcessApiIT` holds the version, the errors and the instance behind one of them; `StartProcessApiImplTest` holds the second look, which one
engine node cannot show.

### 27. A tenant is accepted and silently ignored

The engine has no tenants (gap 2). `tenantId` and `withoutTenantId` are in every supported set, so that an application written for several engines, which passes a tenant
on every call, runs unchanged. The one set without them is that of the signals, which are all refused (decision 26). The adapter does nothing with the value: it is not
sent to the engine, a `DeployBundleCommand` with a tenant is deployed for everybody, a start with one is a start like any other, a message with one goes to whoever waits
for it, a decision is evaluated as without one, and no error or warning is written. `DeploymentInformation`, `ProcessInformation` and the meta of a decision's result carry no tenant. `DeploymentApiIT`, `StartProcessApiIT`,
`CorrelationApiIT` and `EvaluateDecisionApiIT` hold this ("a tenant changes nothing").

A subscription restricted to a tenant is registered like any other and receives every task, whose meta carries no tenant (`ServiceTaskMatchingIT`, `UserTaskDeliveryIT`). One
case is refused: a subscription that names both restrictions, which contradict each other. `AbstractTaskSubscriptionApiImpl` of the API checks that
(`ZenBpmTaskSubscriptionApiImplTest`).

The price is that nothing separates tenants. An application that passes different tenants shares definitions, instances and tasks among them
and is not told. The reference page will say so. The adapter owner chose to ignore a tenant silently on 2026-12-28 (answer to question 16).

### 38. A start by message returns the instance the engine's answer names

`StartProcessByMessageCmd` is sent as `POST /messages` without a correlation key, and the `processInstanceKey` of the answer becomes `instanceId`. The adapter adds no
variable to the payload and makes no second call, so the meta holds `processInstanceId` only: the answer names no definition. This replaces decision 24 of the draft,
which looked the instance up by a variable of its own, before that was built.

Publications of one name are sent in parallel, because the engine starts an instance for each of them (gap 8, closed at the pin). None is repeated, except while no
connection can be opened (decision 7).

**Two answers with `201` started nothing the adapter could return,** and both fail the future:

- `correlated`: an instance that waits for this message without a correlation key, or with an empty one, used it up. That is known and a repetition would not help, so it
  is `ZenBpmException.Permanent` with the status 201. The text names the instance, which may be the row of a sub-process (gap 13), and does not claim that it has the
  payload or went on (decision 25).
- The key or the outcome is missing, or the outcome is one this adapter does not know. A message for an event sub-process may not have reached its instance, or the engine
  is not the pinned one. Nobody knows then what the message did, so it is `ZenBpmException.OutcomeUnknown` with the status 201, and a caller does not simply repeat it and
  start a second instance.

**A `404` or a `500` does not say that nothing was started.** It fails the future with the class the client gives it, `ZenBpmException.NotWaiting` or
`ZenBpmException.Permanent`, and with the text of decision 25, which names the message and does not guess the cause. A `404` has several: no process begins with the
message; a receive task that starts instances has its one active instance already; a new version of the process is being deployed at that moment; or an instance was
created and its first step failed (gap 25). The third is not rare. With eight publishers and thirty versions deployed in a row, 98 of 320 messages were answered `404`
(tried on 2026-12-30), so a rolling update that deploys at startup will see it.

An instance that was started and has failed is not returned here: its failure is the answer. A start by definition differs in that (decision 22).

`StartProcessApiIT` and `StartProcessApiImplTest` hold this.

## Messages

### 25. A correlation that nothing waits for fails the future, and no answer proves which instance was meant

`correlateMessage` publishes with the correlation key. What the engine answers, and what the adapter makes of it:

| Answer | What it says | The future |
|---|---|---|
| `201`, `correlated` | an instance waited, and the message used that up | completes |
| `201`, `started` | no instance waited for this name and key, and the message started a new one | completes, with a warning that names the message and the instance |
| `201` without an outcome | a message for an event sub-process did not reach its instance, for example because that is through and only waits for an event sub-process to end; or the engine is older than the pin and says so to every message | fails with `ZenBpmException.OutcomeUnknown`, status 201 |
| `404` | nothing waits; **or** something took the message and a later step failed (gap 25) | fails with `ZenBpmException.NotWaiting` |
| `500` | a later step failed; or nothing happened, because the message was too large (gap 21) or the instance had failed at a step, also in another branch (gap 36) | fails with `ZenBpmException.Permanent` |

*The last row said "has an incident" until 2026-12-31. An instance in which only a job has one stays `active` and takes messages: `CorrelationApiIT` ("an instance whose job failed for good takes a message in another branch all the same").*

*The plan named two exceptions of the adapter's own, `NoMatchingSubscriptionException` and `MessageNotConsumedException`. Decided by the pipeline on 2026-12-30 in the
owners' place: there are none.* The classes of decision 7 say the same, and `ZenBpmException` is sealed in the client. A second family of exceptions would be missed by an
application that catches the first.

**`404` and `500` prove nothing.** The text of the exception names the message and says that it may have had an effect all the same. The engine's own text differs between
the cases, and is no part of its contract (decision 7), so the adapter does not go by it.

**`correlated` does not say that the instance with this key took the message.** A key that matches nothing goes to whatever waits for the name alone: a process that
begins with the message, or an instance whose event has no key or whose key is an empty string (gap 7). The first is answered with `started`. The second is answered
like a match, and neither the adapter nor the application can notice it. On the other hand this is the only way through the API to an instance that waits without a key,
since `Correlation` always wants one. So a key that belongs to nobody is passed on, and so is an empty one.

**Nor does it say that the instance has the payload and went on.** When the event is in a sub-process and the step behind that fails, the answer is `correlated` all the
same. So it is when a message for an event sub-process would exceed the engine's limit of nested instances: the message is used up, its payload is nowhere, and there is an
incident (both tried on 2026-12-30).

`started` does not fail the future, because the instance runs already and a caller that repeats the command would start another one. An outcome this version of the
adapter does not know completes the future as well, without a word about it: something happened, and a repetition would do it again.

**The adapter keeps no message for later,** and the engine does not either (gap 6). `messageId` and `messageTTL` are refused. An application that may be faster than its
process can set `correlation.retry-window` (the parameter `retryWindow` of `CorrelationApiImpl`): a `404` is then published again, after
pauses that double from 50 milliseconds to a second, and for the last time when the window closes. It is off unless somebody sets it, because **each repetition is one
message more, and the `404` before it may have had an effect:**

- where the first step behind a start event of that name fails, every repetition leaves one more failed instance;
- where an instance took the message and failed, the repetition can start another process that begins with the message.

Only a `404` is repeated. Every other answer ends the window at once, and a failure then says how many messages there were, also when the last answer named no outcome.
The window also ends when the future is done, as after `cancel` or `orTimeout`: the next message was not sent yet, and whoever gave up may have turned to something
else. Waiting with `get` and a time limit does not end it. A message under way is not taken back, also not while it waits for an engine that is away. An engine that
cannot be reached is waited for as with every command (decision 7), so an attempt can end after the window, and is then the last one.

`CorrelationApiIT` holds this on the engine, `CorrelationApiImplTest` and `ZenBpmCommandRetryTest` hold what an engine does not do when a test wants it to: an answer
without an outcome, and the times of the window.

### 26. The signal API exists and refuses every call

ZenBPM has no signals and does not plan them (gap 1; answer to question 7 of 2026-12-14), so the refusal is the lasting behaviour. `SignalApiImpl` exists all the same,
because applications and the testing runtime inject a `SignalApi`; the starter registers it. Emulating signals with messages was considered and dropped:
a signal reaches every waiting instance and needs no key, and a message reaches one.

`sendSignal` returns a future that has failed with `UnsupportedOperationException`. The text names the signal and says that ZenBPM has none. **That is the one refusal
that arrives in the future** and is not thrown by the call as decision 41 says: nothing is wrong with the command that its author could correct, and code written for an
engine with signals has its error handling at the future. *The plan had both rules; that this one holds for signals was decided by the pipeline on 2026-12-30 in the
owners' place.*

Every signal is refused with the same exception, whatever its restrictions and its execution mode. No restriction is supported, and none is looked at, a tenant included,
so that nobody corrects a command that cannot succeed. The payload is not asked for.

`SignalApiImplTest` holds this. `SignalModelsIT` shows what the engine does with models: a catch, throw or boundary event with a signal is refused at the deployment, and
a start or end event with one runs as if it had none.

## Service tasks

### 8. One stream per application, one subscription per job type, and no subscription without a job type

The application has one job stream with its client id, which must be unique among its instances: the engine refuses a second stream with the same
one. Each distinct `taskDescriptionKey` among the `EXTERNAL` subscriptions is one engine subscription, which several API subscriptions share.
When the last of them is removed, the adapter unsubscribes the type.

The engine keeps one lock duration per client and job type, and a later subscription replaces it. When the subscriptions of one type ask for different
`workerLockDurationInMilliseconds`, the longest is sent. A job does not say which duration it was locked with, so for ten seconds after a change the adapter
counts the lock of a new job with the shorter of the two.

A subscription that could never receive a task is refused by the call:

- one for `EXTERNAL` without a `taskDescriptionKey`, or with a blank one. The engine subscribes by job type and knows no subscription to all of them
  (gap 24).
- one for a type that is configured as a type of user tasks. A user task may have a `taskDefinition` of its own, so both kinds can share a job type.
- one with a restriction the adapter does not know, or a `workerLockDurationInMilliseconds` that is no positive number.

`SubscribeForTaskCmd` asks adapters to accept the BPMN element id as a fallback for the key. This adapter does not for `EXTERNAL`: an element id would
be a job type that never receives anything. The restriction `activityId` selects an element within a type.

A job of element type `USER_TASK` can still arrive, for a type nobody listed. No handler of service tasks sees it: it goes back as in decision 10, with a warning
that names the type. The job of an execution listener is delivered like that of a service task, also at a user task.

Subscriptions come and go while jobs arrive. `InMemSubscriptionRepository` of the API keeps them in a plain list, so the adapter ships
`ConcurrentSubscriptionRepository`. The same subscription registered twice is there twice, and each end removes one. One that is only equal stays: an application that registers
the same handler again and ends the first subscription once more would lose the second. It keeps copies of the
restrictions and of the payload description, since the caller's collections may change.

A change reaches the stream one after another, and each reads the repository anew (`JobTypeSubscriptions`). So the last one is right whatever the order they were
announced in, and a late change cannot subscribe a type again that was unsubscribed meanwhile.

`ZenBpmTaskSubscriptionApiImplTest`, `ConcurrentSubscriptionRepositoryTest` and `SubscribingServiceTaskDeliveryTest` hold this.

### 9. The adapter keeps a delivered job locked until the application completes or fails it, up to a maximum

In this API a handler may return long before the task is completed. So `JobLockKeeper` extends the lock of every job this application instance holds when half of it is over, from the receipt of the
job, also while it waits for a thread, until its task ends. Every extension names the client id and the delivery token. Without the token, an extension for an old delivery would prolong the lock
of the next one.

**Each round reads the job first.** An extension that succeeds does not say that the job still waits: the engine extends the lock of a job that was terminated as well, and that holds its slot for longer
(gap 26). When the job has ended, its task ends: with `complete` when somebody else completed it, with `delete` otherwise. So a task whose instance was cancelled ends within half a lock time.
A job that cannot be found or read, or has a state the adapter does not know, is no proof, and its lock is extended.

**After `service-tasks.max-lock-time`, an hour by default, the task is given up.** The termination handler is called with `delete`, the lock lapses, and the engine delivers the job again. Without the
maximum, a task the application forgot would stay locked forever. A subscription that asks for a longer lock than the maximum gets it. While a command of the application is under way, the maximum waits for it.

**The lock is counted on the clock of the application,** from the receipt of the job, or from the moment an extension was sent. The engine's `lockUntil` comes from another clock, which may be ahead, and a lock
that is believed to last longer than it does is lost. When `lockUntil` is less than half as far away as was asked for, a warning says once that either the clocks differ or the engine lowered the lock
time to its own maximum.

**An engine that does not answer** is asked again after 50 milliseconds, then after pauses that double up to an eighth of the lock time and five seconds at most, also after the end of the lock on this clock. That end is no proof
that the lock is lost; only the answer `409` is (decision 40). An outage is one warning and not one for each task.

**A lock should last several times the request timeout of the client,** which is ten seconds by default. The read of a round and its extension follow each other, and each can hang for as long as
that. With the five minutes of the default lock it does no harm; a subscription that asks for a few seconds can lose its lock to one read without an answer.

A delivery without a token comes only from an engine that is being upgraded. Its lock cannot be extended, so its task ends with the lock.

When the delivery stops, the keeper stops after the handlers and before the stream (decision 30).

`JobLockKeeperTest` and `ServiceTaskLockIT` hold this.

### 10. Restrictions are matched in the adapter, and a job that matches no subscription is failed back with its retries unchanged

The engine filters by job type only. The adapter compares the other restrictions after it has the job, with the entry of the same name in the task's meta. The oldest
subscription that accepts a job gets it. A job no subscription accepts goes back with `POST /jobs/{key}/fail`, the same number of retries and a pause, so that another worker can take it. The
Camunda 8 adapter does the same.

A model may give a job no retries, and such a job goes back with one: a failure that leaves none is an incident at once, and the job belongs to somebody else. Its first real
failure is an incident with one as with none.

The pause is at most two seconds up to the tenth attempt and then doubles up to `service-tasks.unmatched-max-backoff`, one minute by default. It comes from the job's `attempt`,
which every failure raises, so it needs no memory.

**Which whole second it is, from none to that maximum, is left to chance.** The engine takes no fraction of a second, and it gives the jobs of a type to its clients strictly in turns (`reserveDelivery` in `zenbpm/internal/cluster/jobmanager/server.go`). Of two applications, two jobs can each go to the wrong one. They do so again, until one of them overtakes the other. So
the pauses of two jobs have to differ widely, and that a job may come back at once helps most. With ten tasks for the one application and then ten for the other:

| Pause | Not all had arrived after a minute | Usual time |
|---|---|---|
| an exact second (the plan) | in two of five runs | |
| its upper half left to chance, one or two seconds at first (2026-12-30, until the test failed in the CI) | in one of 30 runs, and in 1.8 % of 300,000 simulated ones | 7 s |
| none to two seconds at first, as decided | in none of 30 runs, the longest took 11 s, and in 0.007 % of the simulated ones | 4 s |

The simulation follows the source of the engine: its turns, its polling and the order of a batch. Chance gives no guarantee, only odds.

500 jobs nobody accepts came back 6,500 times in the first twenty seconds and 800 times in the next twenty, and a new job of the type arrived after 0.1 seconds. Without the
doubling, each second would see some 500 returns, forever, and each is a write and an entry in the job's failure history. `ServiceTaskMatchingIT` measures both.

The request names the client id and the delivery token. With neither, the lock stands and the pause is ignored. A job that waited in the queue when its
subscription ended goes back the same way.

When the engine does not take the hand-back, the lock lapses and the job comes again. The adapter warns once per job type.

**The price is paid at the engine, and nothing in the adapter can avoid it.** The job's `attempts` and `lastFailureMessage` show the returns. And each return moves the
`retryBackoff` list of the model one step on, as a failure does: a job that was handed back twice waits after its first real failure for as long as the third pause of the
list says (gap 33). So a job type of its own for each application is worth more than a restriction.

### 11. What a pushed job lacks is read once per process instance and cached

A job names its instance but not the process definition (gap 12). `JobEnricher` reads the instance and keeps definition key, `bpmnProcessId`, business key, type and parent: nothing that
ever changes, and neither the state nor the variables. It remembers ten thousand instances and forgets the one that was not asked for longest. Jobs of one instance that arrive together
share the read that is under way. A read that failed or found nothing is not kept.

The element instance key is only at the job itself, so `GET /jobs/{key}` costs one read per task. It is made only when a subscription that comes into question is restricted by
`executionId` or `activityInstanceId`, and only then the two are in the task's meta. Type and element are compared before anything is read, so a job of somebody else's element costs
nothing.

A node that lags behind may not have the instance yet (gap 23), so it is looked for again for two seconds. An engine that is away is asked for five seconds and not for the
thirty of a command, because a thread of the handlers waits. That is the time in which another attempt may begin: one that has begun lasts as long as the engine takes, up to the request timeout
of ten seconds, and each row on the way to the owning instance is a read of its own. After that the job goes back as in decision 10, its handler is not called, and a warning says why.

`JobEnricherTest`, `SubscribingServiceTaskDeliveryTest` and `ServiceTaskMatchingIT` hold this and the next entry.

### 12. `processInstanceId` in a task's meta is the instance the caller started, not the row of a sub-process

The engine keeps a sub-process and a multi-instance body as instance rows of their own (gap 13). The API requires that the `processInstanceId` of a task equals the
`instanceId` returned at start. So the adapter walks up from the job's row while its type is `subprocess` or `multiInstance`, and stops at the first of another type. A called
process is an instance of its own, as on Camunda 8. A type this version of the adapter does not know ends the walk as well: whether such a row belongs to its parent, nobody can say.

### 13. A completion payload is sent with the completion only and reaches the process through the model's output mappings

*On which thread the payload is asked for is superseded by 51 on 2026-12-31: on the caller's. It is still asked for once. The rest holds.*

The engine passes the variables of a completion to the process only where an output mapping of the task names them, and it does so on purpose: an instance should hold
only the variables a mapping names (gap 4). The adapter follows the engine. `completeTask` sends the payload with `POST /jobs/{key}/complete` and writes nothing else: one
call, atomic. A task without output mappings completes, and its payload does not reach the process; the engine keeps it at the job as `outputVariables`. A task in a
sub-process hands a variable on only where the sub-process maps it as well. This holds for service tasks and for user tasks alike, and no property changes it.

The API promises that a completion payload reaches the process, so this is a deviation an application sees, and a silent one: nothing fails. ZenBPM accepts the `zeebe`
namespace, so a model drawn for Camunda 8 can deploy unchanged and then lose its payloads. The adapter cannot see whether a task has output mappings. Therefore this is
to be the first of the deviations on the reference page, every example and test model declares output mappings, and `ServiceTaskCompletionIT` and `UserTaskCompletionIT` show the behaviour.

A BPMN error is the exception: where nothing maps its variables, all of them reach the process (decision 14).

The payload is asked for once, on the thread of the command, also when the call is repeated.

*Before this entry was in force, the plan had the adapter write the payload to the instance before every completion, then made that the default of a property. Both were
dropped on 2026-12-28 on the recommendation of the ZenBPM team (question 5 of the plan).*

### 14. A BPMN error is a failure with an error code

*This entry is about service tasks. What differs for a user task is in decision 19.*

`completeTaskByError` sends `POST /jobs/{key}/fail` with `errorCode`, the message and the payload as variables, in the name of the delivery (decision 15). The engine
routes the code to an error boundary event or an error event sub-process, and raises an incident when nothing catches it. The adapter does not check beforehand whether the
model catches the code. In both cases the engine has accepted what the application asked for, so the task ends with `complete`, and the future succeeds.

**The variables of an error take another way than those of a completion.** An error event with an output mapping hands on what the mapping names. One without a mapping
hands on every variable of the error, where a completion would hand on none (decision 13). That is what the engine does, and the adapter does not even it out. The reference page is to say so.

A blank code is refused by the call: the engine would take the error for a failure without a code and count a retry. A missing message is sent as "Unknown error", since the engine keeps one for every failure.

**When the step after the error event fails, the engine answers `500`,** although the job has ended and the instance took the way of the error (gap 25). The adapter reads the job, ends the task, and
fails the future with a text that says so.

**That the job has ended does not prove that the error ended it.** The instance may have been cancelled at the same moment, and a payload above 4 MiB is answered `500` too, before the job hears
of it (gap 21). So the failure is sent once more, in the name of the same delivery. The engine accepts it when it has recorded it before, and then the task ends with `complete`. It
refuses it for a job that ended otherwise, and then the reason is `delete`, or `complete` for a job somebody else completed, and the text claims nothing. The second answer also frees
the lock, which the engine keeps after a `500` (decision 42). A task that is not open here has no token to name, so its failure is not sent again.

The job of an execution listener cannot end with an error. The engine answers `400`, and the task stays open.

`ServiceTaskFailureIT` holds this.

### 15. A failed task leaves the count of its retries to the engine and names its delivery

A handler that throws fails its task, an `Error` included, and the termination handler is called with `delete`. The request names no count, and the engine takes one off
itself: a count from here would replace one an operator set meanwhile. A pause is sent only when the property `service-tasks.retry-timeout-in-seconds` sets one. It has
no default: without a pause in the request the engine follows the `retryBackoff` of the model, and a default would replace every policy a modeller wrote.

The message is the class and the message of the exception. The request names the client id and the delivery token, like every failure the adapter sends. The token makes
a repeated failure count once, and both release the lock of this delivery and of no other. When the engine does not take the failure, the task ends for the application all the
same, and the job comes again when its lock lapsed.

**A job whose variables cannot be read fails like that too,** once a subscription has accepted it. It would come again forever otherwise, and nobody would see it. So the
variables are read on the thread of the handler, when a subscription is found, and not when the job arrives. The handler was never called, so neither is its
termination handler, and the log says that it was the variables. When nobody accepts the job any more by then, it goes back as in decision 10 and spends no retry.

**`failTask` of the application** sends the retries and the pause of the command where it has them. `retryCount` replaces the number of retries that are left, and `0` is an
incident at once. Without them the same holds as for a handler that throws. The engine takes whole seconds, so a fraction is rounded up. `errorDetails` is appended to the
reason, since the engine has one message field. The task ends with `complete`, because it was failed as the application asked.

A failure that is answered `409` says one of two things: the job has ended, or another delivery of it is the current one. The adapter reads the job. When it has ended, so does the task. When it is
still active, the future fails and nothing ends, unless a repeat was adopted meanwhile: then the failure is sent again (decision 40).

A task that is not open here has neither a token nor a client id. When the answer to such a failure is lost, the future fails with `ZenBpmException.OutcomeUnknown` and nothing is
repeated, since a second failure would spend a second retry. A lock somebody else holds stands, so the job comes again only when that has lapsed.

The engine's default of one retry means that a job without `retries` in the model becomes an incident at its first failure (gap 14). The reference page is to say so and to recommend `retries` in the
model, or `JOBS_DEFAULT_RETRIES` on the engine.

`SubscribingServiceTaskDeliveryTest`, `ZenBpmServiceTaskCompletionApiImplTest`, `ServiceTaskDeliveryIT` and `ServiceTaskFailureIT` hold this.

### 16. `payloadDescription` is applied in the adapter

The engine sends every variable of the scope with a job (gap 17). The adapter keeps all of them when `payloadDescription` is `null`, none when it is empty, and the named
ones otherwise, as the API defines. A task of a multi-instance element has its item and its mapped inputs only (gap 30). The adapter does not add the other variables of the
process, because the model decides what a task gets.

`ServiceTaskDeliveryIT` holds this ("a handler receives a task with the whole payload, with a named part of it, and with none"; "a task of a multi-instance element has its item and the mapped
input, and no other variable of the process").

### 30. Spring Boot is the first runtime; delivery starts at `RUNNING` and stops at `STOPPING`, in an order that keeps what still runs alive

Client and core know nothing of Spring, so that Quarkus can follow. In Spring Boot the process application lifecycle of the Process Engine API starts and stops the deliveries, through `ZenBpmDeliveryLifecycle`.

**The starter does nothing until it is asked to.** Without `dev.bpm-crafters.process-api.adapter.zenbpm.enabled` there is no bean of the adapter. The prefix is the one of the other adapters, so an
application changes one word when it changes the engine (answer to question 12). The two delivery strategies are required, as in the Camunda 8 adapter, and have no default: whether somebody delivers tasks is for the application to say.

A value that is missing or cannot work stops the start with the full name of its property and what is wrong with it, and without a stack trace. The checks stay in the client and the core, and the starter asks them about one property at a time, which is how it knows the name.
The metadata an IDE reads is written by hand: Spring Boot's processor does not see the default values of Kotlin and writes `0` in their place. `ZenBpmAdapterPropertiesTest` holds all of this, and compares the metadata with the class.

**Nothing is delivered before `RUNNING`,** however the application subscribes: in a listener for `TaskSubscriptionRegistrationEvent`, in a participant of the lifecycle, or before the lifecycle begins. The first look for user tasks comes at once then, and not after the first interval as in the Camunda 8
adapter, because an application that starts again has tasks that wait. The next one follows `user-tasks.schedule-delivery-fixed-rate-in-seconds` after the end of the one before, so that a handler that took long is not followed by all the looks it held up. A look that throws is logged, and the next one comes all
the same.

**The stop at `STOPPING`.** The engine drops the locks of a client the moment its stream ends and hands the jobs to another client at once. An unsubscription alone keeps them. So
`SubscribingServiceTaskDelivery.close()` first unsubscribes every type, then waits for the handlers that run and for the commands that are under way, and closes the stream last. A handler
that is running can still complete its task. It need not wait for the answer: without the second wait, a task whose completion was on its way went to another application instance (tried on 2026-12-30, `ServiceTaskDeliveryIT`). The adapter's own calls count as well, a failure after a handler threw and a hand-back.

**All waits share one time, `service-tasks.shutdown-grace`,** the one for a look at the user tasks included. What still runs then goes on without its lock. With the five seconds the commands have when the context closes (decision 47), one second at the most to interrupt them, and one second at the most for the connection
of the stream, the adapter holds the end of an application for the grace and about seven seconds, so with the default for less than the 30 seconds Kubernetes gives a pod.

**The time of a web server comes on top.** The lifecycle stops before the web server, whose graceful end begins only when the deliveries have ended, takes requests until then, and has `spring.lifecycle.timeout-per-shutdown-phase`, 30 seconds, for itself. So an application with long requests lowers one of the
two times or raises the one after which it is killed. The adapter cannot shorten this: which of the two matters more is for the application to say.

**It may come without a start, or not at all.** After a start that failed, version 2026.11.2 of the lifecycle, which the starter brings, sends nothing: Spring only closes the beans, and they end everything themselves. The version after it sends `STOPPING` alone. Both work
(`DeliveryLifecycleIT`, "a start that fails before RUNNING leaves nothing behind", and `ZenBpmDeliveryLifecycleTest`, "a stop can come without a start, and a start after it delivers nothing"). An application should not rely on `STOPPING` for what has to happen after a failed start.

**A delivery of user tasks of the application's own** (a `RefreshableDelivery` bean) that is `AutoCloseable` is closed at `STOPPING`, because that tells a look that runs to call no further handler, and by Spring once more when the context closes. Its second `close()` must do nothing.

**The adapter keeps an application alive while it delivers something to it,** with one thread that is no daemon, from `RUNNING` to `STOPPING`. All its other threads are daemons, and a worker without a web server would end right after its start. The Camunda 8 client has such threads as well. With `CUSTOM` for service tasks
and `CUSTOM` or `DISABLED` for user tasks, whoever delivers has to see to that; `spring.main.keep-alive=true` does it.

**A context that was paused delivers nothing any more.** The lifecycle has no way back from `STOPPED`. Spring's tests pause a context they keep for later, when a test class with another one comes, and start it again. An application whose tests need the deliveries then sets `spring.test.context.cache.pause=never` in
`spring.properties` or as a system property; the other values are `on_context_switch`, which is the default, and `always`.

A job that waits for a thread is not started, and neither is one whose variables were still being read. A handler that throws after the stop began does not fail its task: the shutdown is the cause, and with one attempt it would be an
incident. The tasks that are open then are forgotten without a call of their termination handler, and the engine gives them to another instance of the application.
`SubscriptionRepository` does not name them any more, and no later delivery is taken for a repeat of theirs. Only a command still finds them, from a handler that outlives the grace, and names their
delivery: a failure without that name would spend a retry of whoever has the task by then.

An unsubscription has the same effect on what was not started: a job whose handler was not called yet goes back.

*Decided by the pipeline on 2026-12-30 in the owners' place, where the draft says less or something else: the wait for commands, the one grace, the time between two looks, and the thread that keeps the application alive.
Until then this entry had the core only, and its stop waited for handlers and not for commands. The rest of what it said still holds.*

`SubscribingServiceTaskDeliveryTest`, `JobLockKeeperTest`, `ServiceTaskDeliveryIT` ("a task that was open when the application stopped goes to the next one at once") and `ServiceTaskLockIT` ("an
unsubscription alone keeps the lock of an open task") hold this for the core. In the starter `DeliveryLifecycleIT`, `DeliveryStopIT`, `KeepAliveIT`, `ZenBpmDeliveryLifecycleTest` and `ScheduledUserTaskDeliveryTest` do.

### 48. An application starts when its engine is ready, or not at all, and its health is that of the engine's REST API

*Decided by the pipeline on 2026-12-30 in the owners' place. The plan named the wait and the health indicator, and said neither what happens when the time is over nor what counts as healthy.*

**The start waits for the engine** for up to `engine.startup-wait`, by asking `GET /system/health/ready` every two seconds. When a cluster or a compose file starts, engine and application come up together, and without the wait the first deployment or start of the application would fail. It waits with every delivery
strategy, since an application may send commands without having tasks. A line in the log says when the wait begins, and one every ten seconds what the last answer was, so that it does not look like a hang.

The time limits when the last question begins, and not how long its answer takes. So a start that fails can take `engine.request-timeout` longer than `engine.startup-wait`, and an engine that is ready with this last answer is taken.

**When the time is over, the start fails,** with the address, the last answer and the properties to look at as the last lines of the log. An application that ran on would look healthy to whoever started it, and could do nothing. An answer that no repetition changes ends the wait at once, for example a `404` from something that is
no ZenBPM. `PT0S` asks once. An application that has to start without an engine, in a test for example, leaves the adapter switched off.
There is no API then, and whoever injects one brings a replacement.

**Spring Boot's own `liveness` is down during the wait,** and so is `readiness`: the lifecycle begins with `ApplicationStartedEvent`, when the web server runs already and just before Spring Boot calls the application live. A liveness probe with the usual numbers restarts a pod after
half a minute, before the wait is over and its message is written. So an application in Kubernetes has a startup probe that allows for more than `engine.startup-wait`.

**It comes right before the phase `INFRASTRUCTURE_READY`,** at the number below it. Participants of one phase run in the order they were registered in, and the beans of an application register before those of an auto-configuration. An application that deploys its processes at
`INFRASTRUCTURE_READY` would do so before the wait.

**An application that is closed while it waits** gives the wait up. Spring does not stop a lifecycle that is still starting, it only closes the beans, and the start would go on asking until its time is over. It ends as well when the engine
says just then that it is ready, so that the start does not go on in a context that is closing.

**The health contributor `zenbpm`** is there when the application has Spring Boot's health, which comes with the actuator. It is up when the engine answers that it is ready. That something answers is not enough: an engine without a leader answers `503` and takes no call; its reasons are among the details. One question is one
request, which takes `engine.request-timeout` at most. Whoever asks for the health with less patience than these ten seconds shortens it.

**The job stream changes nothing in the health.** Its state is a detail, and so is the phase of the lifecycle. The stream opens again by itself, all instances of an application lose it together, and with a health that is down they would all be taken out of service, although the calls over REST work.
The two details also say why nothing arrives after a stop or in a paused context (decision 30).

Spring Boot does not make a contributor part of its groups `readiness` and `liveness`, and the adapter does not change that. An application that should get no requests without its engine adds `zenbpm` to `management.endpoint.health.group.readiness.include`. In `liveness` it does harm: a restart of the application brings no engine back.
`management.health.zenbpm.enabled=false` switches it off.

`ZenBpmEngineWaitTest` and `StartupCheckIT` hold the wait, `ZenBpmHealthIndicatorTest` and `ZenBpmHealthIT` the health, and `WithoutOptionalJarsIT` that an application without Spring Boot's health starts.

### 40. A delivery is identified by its token, and a repeat for the same application instance is adopted

`taskId` is the key of the job, and one job can be delivered several times. `SubscriptionRepository` knows task ids only, so the adapter keeps the open deliveries itself,
in `OpenDeliveries`, one object for each. The stream, the thread of the handler and others act on it at the same time. **Ending it is one atomic step, which exactly one of them
wins,** and the winner has the termination handler called, once. A delivery whose handler was never called ends silently.

When the stream breaks or the engine restarts, the engine hands every open job out again at once (gap 15). If such a job comes back to the application instance that still holds it,
with the same `attempt`, the adapter takes over the new token and lock and does not call the handler again: the work is still in hand. That holds also while the handler
runs or the job waits for a thread. With another `attempt` it is a new delivery. The old one is terminated with `delete` first, and the new one is handed to its handler after that.

An answer to a call of an old delivery never ends the current one. A failure that is refused because a repeat was adopted just then is sent again with the token of that repeat.
The engine may hand the next attempt out before it has answered the failure. Then the old delivery is over, and the answer tells how it ended: with `complete` when the engine took the failure of the
application, with `delete` when somebody else had failed the job. The handler of the next attempt is called after that.

The termination handler of the application runs on a thread of its own when the stream or the lock keeper ended the task. What it throws is logged and changes nothing.

**The commands of the application** name a task by its id, so they find the delivery that is open when they are called.

- When the engine has accepted a command, the termination handler is called with `complete`, and the future is completed after that. Of two
  commands that are sent at the same time and are both accepted, that holds for the one that was answered first. The reason `complete` means that the task ended
  as the application asked, as in the Camunda 8 adapter. Every other end is `delete`.
- A termination handler that throws is logged and does not fail the future, because the task is complete.
- An answer that says the job is gone ends the task with `delete` and fails the future.
- Every other exception leaves the task open and its lock with this application instance, so that the application can try again. One answer needs a look: the
  engine answers `500` also when it has carried the command out and a later step failed (gap 25). So the adapter reads the job after a `500`, and again for two seconds while it has not ended (a read that has begun lasts up to the request timeout). Has it ended, then
  so does the task, and the exception says so. Whether an error ended it is asked as decision 14 says.
- A command for a task that is not open here is sent all the same, and nobody is told of its end. Another application instance may have got the task, or this one before it was
  started again. The engine accepts a completion from anybody, also a late one of a delivery that is over. The adapter cannot prevent that across application instances, so handlers must be safe to
  repeat (gap 15).

**While a command is under way, it decides.** The engine may have carried it out already and only the answer is missing. A handler that throws after it sent a command without waiting for
it does not fail its task at once: the task fails when the command did not end it. No thread waits for that. The lock keeper goes on extending the lock, since the repetitions of the command end with
it, and ends nothing meanwhile: a job it finds completed, or a lock that was given back, is then the work of that command.
The same holds when the failure of the handler was sent first, and when the next delivery arrives: the end is told with `complete` as soon as a command was accepted, and with `delete` when the
last one was refused. A refused command does not know what ended the task, so it leaves that to the others that are still under way. So the future of a command waits for the termination handler in these cases too.

**A lock that is lost** is an extension answered `409`, and it has two causes that look the same. Either somebody else has the job, or the stream broke: then the engine gave up every lock at once, and
the job comes again when the stream is back, after a second at best and thirty or more at worst. The plan ended the task at the first `409`. That would end it just before the repeat arrives, and the handler would be
called a second time while its first work is still in hand. So the keeper stops extending and leaves the delivery open for a repeat, for as long as the stream is not connected and five seconds after that.
The repeat arrived within 0.1 seconds after the stream was back. When none comes, the job is read once more, and the task ends with `complete` when it was completed and with `delete` otherwise, unless the
repeat arrives during that read. The
maximum of decision 9 ends it earlier. A completion is accepted all that time, when the job is still active.

A delivery that was given up at the maximum is over and is not adopted: the job calls the handler again.

One limit: after an incident is resolved the engine counts `attempt` from 1 again (`zenbpm/pkg/bpmn/incident_api.go`). A job of such a delivery can carry the number of one that is still open here, and would be taken for its repeat. It takes an
incident that was raised by somebody else's failure while this instance held the task.

A user task has no lock and no token, so nothing of this entry but the rule holds for it: ending is one step that one caller wins, and the winner has the termination handler called. Decision 17 says how, with one exception to "the future is completed after that".

`OpenDeliveryTest`, `SubscribingServiceTaskDeliveryTest`, `ZenBpmServiceTaskCompletionApiImplTest`, `JobLockKeeperTest` and `ServiceTaskRepeatIT` hold this.

### 42. The cap of a job type is raised by its tasks that are open after their handler returned

The engine counts a locked job against `max_active_jobs` until the task is completed (gap 16). In this API a task may stay open long after its handler returned. With a fixed cap of 32, the 32nd such
task would stop its job type, and after the maximum of decision 9 the engine would hand out the same old tasks first.

So the adapter subscribes the type again with `service-tasks.max-active-jobs` plus the number of its open tasks whose handler has returned, and lowers the number when they end. The configured number then limits
the jobs that run or wait for a thread. The locks already held stay valid. Changes are collected for a tenth of a second, so that a burst of tasks does not send a subscription each.

**A task may end here before its lock ends at the engine,** and holds its slot until then: one that was given up at the maximum, one whose job was terminated or failed by somebody else, one whose failure
or hand-back the engine did not take, and one whose command was answered `500` though its job has ended. The cap counts such a job until a second after the end of its lock, or new tasks would wait for it.

The Camunda client frees a job's slot when its handler returns, so an application moved from Camunda 8 is used to this. The VanillaBP adapter does the same (its decision 37). The price is that one application
instance can collect many open tasks. The engine lowers a cap above its own maximum, 1000 by default, without saying so; the adapter warns once when it asks for more.

`JobLockKeeperTest`, `ServiceTaskLockIT` and `ServiceTaskFailureIT` hold this.

## User tasks

### 17. User tasks are delivered by polling the job list, and the stream never subscribes a user-task type

The engine tells nobody of a user task (gap 9), so `PullUserTaskDelivery.refresh()` looks for them: it lists the active jobs of each configured user-task job type, keeps those with the element type
`USER_TASK` and no listener event type, and compares them with what it delivered before. The core has no clock: whoever sets the adapter up calls `refresh()` again and again. In the starter that is `ScheduledUserTaskDelivery` (strategy `SCHEDULED`, decision 30).

| What a look finds | What the adapter does |
|---|---|
| a task its subscription has not received yet | delivers it with reason `create` |
| a delivered task whose assignee is not the one that was told | delivers it with reason `assign` |
| a delivered task whose payload this application instance changed | delivers it with reason `update` (decision 20) |
| a delivered task, unchanged | nothing |
| a delivered task that is not listed | reads its job by its key, see below |

**A task that is missing from a list is not proof that it ended.** The engine pages by position, so a task on page two is skipped when one on page one completes between the two requests (`zenbpm/docs/reference/jobs.md`). The job itself tells, and it tells a completion elsewhere from a
cancellation. `active`, or a state this version does not know: nothing. `completed`: the task is terminated with `complete`. `terminated` or `failed`: with `delete`. No such job: with `delete`, but only when the next look finds the same, since a node that lags behind answers so too. A read
that fails ends nothing, and a look that failed on any page of any job type ends no task at all. A job that cannot be read is asked for last at the next look, so that it keeps no other end away.

**An ended task is not delivered because an old list still has it.** Its key is remembered until two complete looks in a row, begun after the end, do not list it. How it ended decides what a list means that has it. `completed` and `terminated` are final. A job that failed becomes active again, with the
same key, when its incident is resolved, and the engine maps its inputs anew. So a task that ended in any other way than those two is read by its key when it is listed again two seconds or more after its end, and is delivered as a new one when it is `active`. What the application did to the payload before the end no longer hides an input.

**A task has one subscription at a time,** the oldest that accepts it, as with service tasks. Subscriptions are compared by identity: an application that unsubscribes and registers the same handler again has a new one that equals the old, and the new one
gets every open task as a new one, as the API promises. After an unsubscription the old handler hears of no change any more. It is still told of the end of a task it had, unless another subscription got the task meanwhile. So the adapter looks while a task is open, also when nobody
subscribes any more.

**A payload is not compared.** The engine marks no change, and reading the variables of every open task at every look would cost one request per task. So a change of the payload made elsewhere is not delivered (gap 9).

**The look costs little for what does not concern the application.** A task of an element nobody subscribed to, or one that was delivered and has not changed, costs no request. The process instance is read for a delivery, and for a subscription whose restriction names it when all
else fits; what it says of itself is remembered.

**All pages are read before the first handler is called.** The engine pages by position, and a handler that completes its task would shift the tasks of the next page.

**A page the engine refuses with `500` is read again in smaller ones.** The jobs of a page may have more variables together than the engine can answer with (gap 21), and would have at every look: no task behind that page would ever be
delivered, and no end told. The status does not say that this is the reason, and no code reads the text (decision 7). So the adapter asks for 50 jobs, 25, 5 and single ones. A job that is refused even alone is passed over, with one warning that names its type and position, and the look
counts as complete, because whether a missing task has ended is asked of its own job. When five neighbours are all refused alone, the reason may be another one. Then a page far behind the last job is asked for: it is empty and
cannot be too large. When the engine answers it, the look goes on behind the five, and otherwise it has failed as with any other failure.

**The look repeats nothing else within itself:** the next one is the repetition. An outage is one warning and not one per look. The tasks of the pages that were read before a failure are delivered.

**The handlers run one after another on the thread of `refresh()`,** so that what happens to a task arrives in order. A handler that takes long delays the other user tasks and no service task. While a look runs, another call of `refresh()` does nothing, also one a
handler makes itself. `close()` ends the delivery: no further handler is called, and nobody is told what becomes of the open tasks, not even of an end that waited for its handler to return.

**A handler that throws does not end the look.** The application may have stored the task before it threw, so the task stays known and its delivery stays owed with the same reason. It is offered again at the next look, then two looks later, then four, up to
64. A new subscription does not inherit the pause. While `create` is owed, a new assignee is no `assign`: the application has not had the task yet.

**The commands of the application** act on the same state (`OpenUserTasks`), on threads of their own:

- Ending a task is one atomic step, which one caller wins. No handler is called for the task after that, also when a look was just preparing the delivery. The winner has the termination handler called: a look on its own thread, a command on the thread of the command and before its future is completed.
- **One exception: while the handler of the task runs, the look calls the termination handler as soon as the handler has returned,** and the future of the command does not wait for that. A handler may itself wait for the future, as with `completeTask(...).get()`. And an application that stores a task in its handler
  and removes it at the termination, as `UserTaskSupport` of the API does, would keep the task forever if the termination came first.
- While a command is under way, no look ends its task: the command knows how it ended. The same holds between commands. One that only finds that the task has ended, because the engine refuses it or its job says so, leaves the end to those that are still under way, since one of them may
  have ended the task and wait for its answer. The one that did it tells `complete`. If none did, the last of them tells what was found.
- A handler that throws after its task ended gets nothing again.
- What a command learns of a task is remembered only while looks come by, which forget it again. Under the strategies `CUSTOM` and `DISABLED`, and after `close()`, a command remembers nothing. Under `CUSTOM` the termination handler is called for a task that the application's own delivery registered
  with `SubscriptionRepository.activateSubscriptionForTask`, with nothing but the task id and the reason, as the Camunda 8 adapter does.

**The strategy** is `SCHEDULED`, `CUSTOM` or `DISABLED`. `CUSTOM` creates no delivery, as in the Camunda 8 adapter; a subscription is still accepted, because a delivery of the application's own may serve it. Unlike there, the starter has the APIs to complete and to change
user tasks with every strategy: they need no delivery, service tasks have theirs with `CUSTOM` as well, and an application that asks for one would not start without it. `DISABLED` is for an application without user tasks: nothing polls, and a
subscription for a user task is refused with `UnsupportedOperationException`, whose message names the property, so that nothing waits for tasks that never come. Completing and changing a user task by its id are not affected.

The stream is not used: a subscription would hold a lock for as long as a person takes, and it would not report a cancelled task. Execution listeners do not help: a `start` listener runs before the task's job exists, and none runs on cancellation.

*Decided by the pipeline on 2026-12-30 in the owners' place, where the draft says less or something else: the completion with `CUSTOM`, one subscription at a time and compared by identity (the draft remembers a delivery "for each task and subscription"), the pages before the handlers, the pauses in
looks, what is owed after a failure, that a missing job has to be missing twice, that a failed task can come back, the smaller pages, who is told of an end after an unsubscription or by which of several commands, and the exception for a handler that runs.*

`PullUserTaskDeliveryTest`, `ZenBpmUserTaskCompletionApiImplTest`, `UserTaskDeliveryIT`, `UserTaskTerminationIT`, `ZenBpmTaskSubscriptionApiImplTest` and, with the `UserTaskSupport` of the API as the handler, `UserTaskProcessIT` hold this.

### 18. A user task is identified by its job key, and its `taskDescriptionKey` is the element id

`taskId` is the job key as a string. A subscription's `taskDescriptionKey` is compared with the element id of the task, as in the Camunda 8 adapter, and `null` matches every user task. A blank one is refused, since no element has such an id. The other restrictions are matched as in
decision 10. A `workerLockDurationInMilliseconds` has no effect, because a user task has no lock, but one that is no positive number is refused.

The job types that count as user tasks are configured, with the engine's default `user-task-type` as the default, because the job list cannot be filtered by element type. A user task with a `taskDefinition` of its own is delivered only when its type is configured.

*Decided by the pipeline on 2026-12-30 in the owners' place, where the draft says nothing: a blank `taskDescriptionKey` is refused, and so is a lock duration that is no positive number.*

`UserTaskDeliveryIT` ("a user task with a job type of its own is delivered only where that type is configured") and `ZenBpmTaskSubscriptionApiImplTest` hold this.

### 19. User tasks are completed, and ended with a BPMN error, through the job calls

`completeTask` completes the job with the payload, as decision 13 says, in one call.

**No other kind of task is ended by mistake.** The engine would complete the job of a service task just as well. So the adapter reads the job first and refuses one that is none of a user task, the job of an execution listener included, with an `IllegalArgumentException` in the future. It does not
read the job of a task that this application instance has delivered: that is known to be a user task. A task the engine does not know is looked for during two seconds, since a node may lag behind, and then the future fails with `ZenBpmException.Gone`.

**A user task that has ended is left to the engine,** which accepts a completion that is repeated. An application that completes a task again because the answer to the first call was lost gets the same as with a service task. A task that was cancelled or failed is refused by the engine.

What becomes of the task is as in decision 40:

- accepted: it ends with `complete`, also when the next step of the process fails (tried: the answer is `201`, and the instance has an incident).
- `409` or `404`: it ends, with `complete` when the job turns out to be completed and with `delete` otherwise, and the future fails.
- `500`: the job is read, for two seconds. Has it ended, so does the task. Otherwise the task stays open. That is so when the process instance has failed in another branch, which the engine names in its answer (gap 37).
- any other failure: the task stays open.

`completeTaskByError` fails the job with the error code, which the engine routes like any BPMN error (decision 14). The Camunda 8 adapter can do that only for user tasks that are jobs. Accepted, the task ends with `complete`, whether an event caught the error or not. Nothing in the answer says which, and
an error nobody caught leaves a failed job, whose task comes again when the incident is resolved (decision 17).

**A user task has no delivery to name** (the engine refuses a token for one), so an error cannot be repeated safely, and the client does not repeat it. When the answer is lost, the future fails with `ZenBpmException.OutcomeUnknown`, the task stays open, and the next look finds out. It then ends with
`delete`, since nothing proves that the error ended it. For the same reason a `500` behind which the job has ended means `delete`, and the text of the exception claims nothing.

*Decided by the pipeline on 2026-12-30 in the owners' place: the draft refuses "a key that is not an active user task", which would call a repeated completion of a completed task a failure, and it reads the job before every call.*

`ZenBpmUserTaskCompletionApiImplTest` and `UserTaskCompletionIT` hold this.

### 20. A user task's assignee and payload can be changed; candidates and dates cannot

Before any change the adapter reads the job. One that is no user task is refused with an `IllegalArgumentException` in the future, as in decision 19: the engine would assign a service task's job. **A task that has ended is refused as well,** with `ZenBpmException.Gone`, and ends here at the latest. The engine would
assign it with `204` (tried). A task that ends between the read and the change is still changed after its end, and the future succeeds; the engine has no call that would tell.

**The assignee.** `AssignTaskCmd` calls `POST /jobs/{key}/assign`. `UnassignTaskCmd` makes the same call with an empty name, which clears the assignee (`zenbpm/openapi/api.yaml`, since #1008). The empty string is sent rather than `null`, because an engine before that change refuses `null`. An
`AssignTaskCmd` with a blank name is refused by the call and points to `UnassignTaskCmd`.

**Nothing marks the task for a delivery after an assignment.** The look compares the assignee with the one the handler was told (decision 17), and so finds every change, whoever made it. A mark would deliver the old assignee when the list is older than the command, and then the new one in a second
delivery. The price is that a command which sets the assignee the task already has delivers nothing. And a list that is older than the one before it, from a node that lags behind, tells the former assignee once more, and the next look the right one.

**The payload of a user task** is the current variables of its instance row, plus those input variables of the job whose names the row does not have. The input variables alone would be stale: they are a copy of the whole scope, taken when the task was created. A name the row has with
`null` is not lacking.

For a task of a multi-instance element the order is reversed: the job's input variables win. They hold the item of this iteration and the mapped inputs only, while the row holds the variables all iterations share, so a process variable named like the item would hide it. The row's
`processType` tells the two cases apart.

**Changing the payload.** `UpdatePayloadTaskCmd` and `DeletePayloadTaskCmd` change the variables of the row the task is in, since the engine has no variables of a task (gap 11): one `PATCH` for all values, and one `DELETE` for each name. The next look delivers the task with reason `update`, or with `assign` when the
assignee changed as well. What the command supplies is asked for once, and an empty payload or list sends nothing.

- *A name that does not exist* is answered `404`, and that is what was asked for. So a command with several names does not stop halfway.
- *A deleted variable* would come back from the job's copy. The application instance that deleted it hides the copy, in a process test also after the task has ended (decision 49). If the task comes again (decision 17), it has new inputs, and none is hidden. Another instance still shows the old value. The row is never hidden: when anybody sets the variable again, it is there.
- *What belongs to one iteration* of a multi-instance element, its item and its mapped inputs, cannot be changed: a `PATCH` changes the row of all iterations, and neither what this task shows nor what it is completed with. So a command that names one of them is refused, with `UnsupportedOperationException` in the
  future, before anything is sent. The other variables of the row can be changed. When the row cannot be read for two seconds, nobody can tell, and the command fails without a change.
- *Other tasks that show the same row*, parallel ones or other iterations, have the new value when they are read or delivered next, and are not told of it: the `update` goes to the task the command named.
- *A node that lags behind* (gap 23) may not know the row or the variable yet. A `404` for the row is asked again for two seconds, and so is one for a variable this application instance set less than two seconds ago. If the engine still knows no such variable
  then, the future fails with that `404`: somebody else may have deleted it, but nothing proves it. And the look after a change may read the old payload. So the payload is read once more two seconds
  after the change, and delivered with `update` if it differs from what the handler was given, which the adapter remembers as a SHA-256 digest and not as a copy. That is one more read for each change that a look tells within two seconds.
- *A change whose answer never came* is told only if that second read finds it.

**What ZenBPM does not have is refused by the call,** with `UnsupportedOperationException` and before anything is sent: every command for candidate users and groups, every one for a due or a follow-up date (gap 10), and a kind of command this version does not know. `ClearPayloadTaskCmd` is refused too: it would delete
the variables other tasks need.

**A `CompositeModifyTaskCmd` is checked as a whole first,** with every command nested in it, so one part that is not supported, or a value that cannot be written as JSON, means that nothing was done. The job is read once. The parts are then carried out in their order, each with a call of its own, because the engine has no call for all of them. When one fails, the parts before
it stay done. The future fails, and the text says what was done, with the names of the variables and without values or persons. An empty composite does nothing and succeeds.

**Four limits an application has to know,** all measured (gap 11). An input mapping whose target has the name of a process variable is hidden by that variable. An output mapping of the task reads the job's copy, so it hands on the value from before the change unless the payload of the completion has the name. A change in a
sub-process stays in the sub-process, unless that maps the variable. A change at a multi-instance element is seen by all its iterations and is lost at its end.

*Decided by the pipeline on 2026-12-30 in the owners' place: the draft promises a delivery after every change through this API; an assignment that changes nothing has none. The draft forgets a deleted name when it is set again, which is not needed, since only the job's copy is hidden. The second look at the payload and the refusal of what belongs to one iteration are new.*

`ZenBpmUserTaskModificationApiImplTest` and `UserTaskModificationIT` hold this, and for the payload `UserTaskDeliveryIT` ("the payload has the current value of a variable, and an input mapping with a name of its own"; "each task of a multi-instance element has its own item, also where the process has a variable of that name").

### 21. A user task's meta holds what the engine exposes and nothing derived from the model

The meta carries `assignee`, the task headers as `header.<name>`, `creationDate`, the element id and the key of the element instance, and the process data of decision 11. The engine lists a task without an assignee in two forms, an absent field and an empty string; for both the meta has no
assignee. It does not carry candidate users or groups, dates, priority, a form key or a task name (gap 10). The adapter does not parse the BPMN to fill them in: most are expressions it could not evaluate, and a value that is right for some models and
silently wrong for others is worse than an absent one. A form schema in the variable `ZEN_FORM` reaches the application as part of the payload.

`retries` and `topicName`, which a service task has, are left out: they say something about the job and nothing to a person.

*Decided by the pipeline on 2026-12-30 in the owners' place, where the draft says nothing: `retries` and `topicName` are left out.*

`UserTaskDeliveryIT` holds this ("a user task is delivered once over five looks, with its assignee, its payload and what its meta says"; "a task whose model names no assignee, or whose expression gives none, has none in its meta").

## Testing

### 49. A process test sees an instance with its sub-processes, and looks for user tasks itself

**What an instance is.** Decision 12 holds here too: a sub-process and a multi-instance element belong to their instance, and a called process is one of its own. The engine keeps each sub-process, and the body of each multi-instance element, as a row of its own, and neither the active elements, nor the history, nor the incidents of a row say
anything of those below it. An incident in a sub-process leaves the list of the outer instance empty (tried). So the assertions read all rows of the instance, at any depth. The elements of a called process are not its elements: they would be mistaken for its own `start` and `end`. The queries for tasks go through called processes as well, and
such a task names the called instance as its process instance. So `processWaitsInUserTask` does not find it for the instance that called, and `userTaskIsSelected` does.

Reading the rows takes several requests, and the instance may move meanwhile. An assertion is repeated; a query is not, and may miss a task that is created while it reads.

**Which instances.** A selection that names no process instance looks into those the test started and the processes these called, never into those of others on the same engine. A *handler* is not limited like that and gets the tasks of others as well, as that of an application does. It could not be otherwise for service tasks, which the engine hands to any client that takes their type, and the task of an instance that a timer or a message started would never be handled. An instance that is named is answered for whoever started it, since a test of an application that starts its instances itself has nothing else. It is not cancelled at the end.

**What the assertions mean.**

- *Passed* is an element the instance has entered, also when it still waits there; the contract suites expect that of a user task. A step that failed at its very beginning, as a gateway without a way out does, is not in the engine's history and so was not passed. Boundary events and event sub-processes count from when they are triggered. In
  order means that other elements may be between those that are named. An element of a loop may be named as often as it was passed, and a multi-instance element once for each item. The engine notes that one in the outer row as well, which is left out; without any item it was passed once.
- *Not passed* holds as soon as one look does not find the elements, although the instance may still be on its way to them. When one was passed, it fails at once.
- *Waits* is an active element that has not failed. *Finished* is completed; an instance that was cancelled fails the assertion at once, and one that has failed does when the time is over, since its incident may be resolved.
- *Has incidents* counts those that were resolved, as the adapter for Camunda 8 does.
- A *restriction* that does not fit the instance fails the assertion, and one that means nothing to it is refused. Those to an element (`activityId`, `activityInstanceId`, `executionId`) hold for tasks, for incidents and for where an instance waits, and are refused for a path and for the end. The other adapters ignore them there, and then an assertion holds for another reason than the one the test names. Tenants are accepted and have no effect (decision 27).

An assertion that fails says where the instance stands: its active elements, those of the processes it called, and the open incidents.

**The payload.** That of a user task is the one of decision 20. For it the context remembers what the application deleted until the end of the test, whether a delivery looks for the task or not; the job's copy would show the variable again. A change of an instance's variables returns when it can be read, and fails when that is not so
within two seconds. It is compared as JSON with one kind of number, which rounds as the engine does (gap 21).

**What an operation set off is there when its future is done.** `ProcessTestRuntimeApis` asks for that, and the engine answers earlier (gap 38). So the futures of a start, a completion, an error, a failure and a message wait until the instance has come to rest: none of its tokens runs, nor one of the rows below it, and a second look finds the same. The end of a sub-process is
an exception: the engine stores it first and only then moves the instance around it, and no token runs in between. That takes as long as its writes do, so no pause between two looks is long enough. It is told from what is stored: a token still waits at a sub-process that has completed. The engine does not say which child a token belongs to, so
the model tells the element of each child, by the first element it entered, and the children of one element are given to its entries in the history in the order of both, each to one. No token waits for an event sub-process. Behind one the variables are waited for that its output mappings name. When the
instance had a variable of such a name before, nothing shows whether it has the new value yet, and a test may read the old one.

Some states look as if something followed, and nothing does: a token of an instance that has failed stays running until the incident is resolved, and a few ends of a sub-process are never followed by anything. So when no row has changed for two seconds, such a state is taken for one that lasts, with one
warning, and is not waited for again in this test. Under heavy load the engine took up to 1.3 seconds. A token that runs in an instance without a failure is waited for in full.

A task leads to the outermost instance
around it. The API does not tell whom a message reached, so there all instances of the test are waited for, and before the timers are moved as well. After `zenbpm.timeout` the wait is given up with a warning. It fails nothing, because the operation was carried out, and an instance that goes in circles never rests.

**A query asks once.** The contract has it never wait, so it is not repeated either while the engine cannot be reached. An assertion is.

**Looking for user tasks.** In an application a clock does it (decision 47). The context of a process test has none: every query for tasks and every attempt of an assertion looks once, before it asks the engine anything. So a handler that a test subscribed is called while an assertion waits, whichever it is, also `processIsFinished`. It runs
on the thread of the test, and one that hangs holds the test up.

*Decided by the pipeline on 2026-12-30 in the owners' place. The adapter for Camunda 8 looks for user tasks only when one is asked for; a test whose handler has to complete a task before the process ends would wait there until its time is over.*

`ZenBpmAssertApiIT`, `ZenBpmQueryApiIT`, `ZenBpmPayloadApiIT`, `ZenBpmPayloadApiTest`, `ZenBpmRuntimeApisIT`, `EngineAtRestTest` and `SettlingApisTest` hold this, and in the core `TaskSnapshotsIT`.
