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
engine release it was tested with and promises nothing for newer ones. *Planned with the startup check: the adapter
reads `GET /system/status`, logs the engine's commit, and warns when it is not the tested one.* What identifies an engine
is the commit and not the version, because an engine built from a branch reports the version of the last release.
`git.commitId` holds the first 12 characters of the commit. `ZenBpmEngineContainerIT` holds the engine the tests meet to the
pin that way.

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

*Planned with the testing module:* `timePasses(duration)` makes that call. It lives in the testing module only: neither the
client's production classes nor the starter can reach it. It takes whole seconds, so the duration is rounded up; a zero
duration makes no call and a negative one is refused. The call is never repeated. It moves the timers of every instance on
the engine, so tests that use it must not run beside other tests with timers on the same engine. The contract suites run
there too; a suite or scenario the engine cannot carry is excluded with a reference to its gap, never silently. A test
context remembers the instances started through it, selects tasks among them only, and cancels those still active when it
closes, because a contract scenario may leave its task open and the next one selects a task without naming an instance.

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

### 37. The build has its own root POM and no parent

The bpm-crafters adapters inherit `dev.bpm-crafters.maven.parent:maven-parent`, which carries the Kotlin setup and
that organisation's release configuration. This adapter is released by pbinitiative, so its root POM copies what it
needs of the Kotlin, JaCoCo and dependency-management setup and inherits nothing: the release configuration is its
own, and upgrades arrive on its own schedule.

Three things differ from that parent on purpose. The root POM declares no `<dependencies>`, because they would become
dependencies of every published artifact. Failsafe's `verify` goal is bound, so a failing `*IT` fails the build. The
compiler plugin `spring` is on in the starter only, and `no-arg` nowhere.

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
| reads; completing a job; failing a job with its delivery token; extending a lock; assigning; setting and deleting variables; deploying (with a limit of its own, planned with the deployment); evaluating a decision | starting an instance, by definition or at an element; publishing a message; failing a job without its delivery token; advancing timers |

The calls on the right have no request id in the engine, and an engine node that could not be reached "may have carried a mutation out
all the same" (`callFailure` in `zenbpm/internal/cluster/node.go`). Repeating one could start a second instance or spend a second
attempt. It fails with an exception that says the outcome is unknown, and the application decides. The one exception is a connection that
could not be opened: nothing was sent, so the call is repeated.

A `500` is never repeated. The engine answers it for faults that come back, for example an unknown element id at a start. Repetition
ends after a time the application configures, 30 seconds unless it says otherwise, and for a call about a job before its lock lapses.
Both are looked at again when a pause is over. The end of the lock is counted from the receipt of the job, because the time the engine
names is on the engine's clock.

`ZenBpmErrorsTest` holds the class and the repetition of every call, `ZenBpmErrorsIT` what the engine really answers, and
`ZenBpmCommandRetryTest` the limits.

### 31. Variables are JSON through Jackson, and the engine's number handling is documented, not hidden

Payloads are written and read with the application's `ObjectMapper` when one is present. *That part is planned with the starter;
the client offers the place to plug it in, `VariablesConverter` (decision 44).* Without one, a plain Jackson mapper is used.
The engine keeps numbers as 64-bit floats, so a whole number above 2^53 comes back rounded; the adapter does not wrap large
integers in strings on its own, because the model's expressions would then see strings.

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
- `VariablesConverter` turns a map into JSON and JSON into a map, and is all an application's mapper has to do with. The client
  brings `JacksonVariablesConverter` for Jackson 2; one for Jackson 3 is a class of a few lines. A variable that is `null` is sent
  whatever the mapper is told, because the engine tells it from a variable that is missing. `JacksonVariablesConverterTest` holds that.

The answers are read through annotated constructors and without `jackson-module-kotlin`, which would bring `kotlin-reflect` into every
application. A field the contract promises and an answer lacks makes the answer unreadable, and an enum value the adapter does not
know becomes `UNKNOWN`, so that one row does not take its page with it (`EngineJsonTest`).

**Versions.** Jackson, gRPC and protobuf are compiled against in the versions the starter's Spring Boot manages, `2.21.4`, `1.80.0` and
`4.34.2`, and not in newer ones. An application's platform decides which versions it gets; Quarkus has newer ones. Protobuf refuses to
run classes generated by a `protoc` that is newer than the runtime, so the VanillaBP adapter's newer versions would have failed on
this adapter's own starter.
