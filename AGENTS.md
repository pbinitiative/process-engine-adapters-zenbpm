# AGENTS.md

## 1. Overview

This repository implements the bpm-crafters Process Engine API for the ZenBPM engine. It is a Maven multi-module
project in Kotlin, modelled on `process-engine-adapters-camunda-8`. It is built epic by epic after the plan in
[docs/plan/00-roadmap.md](docs/plan/00-roadmap.md). What is planned and not built yet is marked *planned* here.

## 2. Folder structure

- `pom.xml`: the root build. It has no parent and holds every version.
- `engine-adapter`
  - `zenbpm-client`: talks to the engine over REST (`ZenBpmRestClient`) and gRPC (`ZenBpmJobStream`), knows nothing of the Process
    Engine API. It holds the copies of the engine's `api.yaml` and `zenbpm.proto`; do not edit them, the README says how they are
    replaced. The build generates the classes of the job stream from the proto file into `target/generated-sources`; nobody commits them.
  - `zenbpm-core`: the API implementations and the task delivery. `EngineCommands` runs the commands of every API, `deploy` holds
    the deployment of BPMN and DMN files with the check of each, `process` the starts, `correlation` the messages that reach waiting instances and the refusal of signals, `decision` the evaluation of decisions and what their results look like, and
    `task` everything about tasks. Service tasks: `SubscribingServiceTaskDelivery` hands the jobs of the stream to the handlers,
    `OpenDelivery` is the state of one task, `JobLockKeeper` keeps it locked, and `ZenBpmServiceTaskCompletionApiImpl` completes
    and fails it. User tasks: `PullUserTaskDelivery` looks for them and hands them to the handlers, `OpenUserTasks` has the
    state of each, `ZenBpmUserTaskCompletionApiImpl` completes them and ends them with an error, and
    `ZenBpmUserTaskModificationApiImpl` changes them.
  - `zenbpm-spring-boot-starter`: what Spring Boot adds. `ZenBpmAdapterProperties` are the properties, `ZenBpmClientAutoConfiguration` and `ZenBpmAdapterAutoConfiguration` the beans,
    `ZenBpmStartupCheck` waits for the engine, `ZenBpmDeliveryLifecycle` starts and stops the deliveries, and `ZenBpmHealthIndicator` is the health. The metadata an IDE reads,
    `spring-configuration-metadata.json`, is written by hand: a property goes into it, into the class and into the table on the reference page. `ZenBpmAdapterPropertiesTest` and `PagesConventionTest` compare them.
  - `zenbpm-testing`: the engine-neutral process tests of `process-engine-api-testing`, on ZenBPM. `ZenBpmProcessTestInitializer` is found under the qualifier
    `zenbpm`; `ZenBpmProcessTestContext` is an application instance for one test, on the engine all tests of the JVM share, and cancels what the test started.
  - `zenbpm-test-container`: the engine in a container, and a relay that cuts a connection, for tests.
  - `adapter-testing`: fixtures shared by the adapter's own tests, and the tests of the repository's conventions. Not
    published. `logged` returns what the client or the core logged meanwhile; `TestModel` reads a model under an id of its own, so that two tests on the shared engine do not meet; `EngineRequests`
    asks the engine without the client.
- `bom`: the versions of the published artifacts, and of the Process Engine API they are built with. An application imports it, so whatever it names can overrule a version the application has:
  nothing else goes into it, and `bin/check-published.py` holds it to that.
- `bin`: `build-engine-image.sh` builds the image of the pinned engine, `check-engine-copies.sh` compares the copies of the engine's
  files with the engine, `run-example.sh` runs the example as its README says, `stage-artifacts.sh` puts what would be published into a folder, where `check-published.py` checks it against `published-artifacts.sh` and the needs of
  an application, `run-quickstart.sh` builds and runs the quickstart from there, `release.sh` has the steps of a release and of its dry run, `publish-snapshots.sh` publishes the snapshots, `add-bpmn-diagram.py` gives a model a diagram, `list-skipped-tests.py` names the tests the last build skipped.
- `examples`: the example application of the Camunda 8 adapter on ZenBPM, in plain Java. `java-common-fixture` names no engine, `java-zenbpm` has the starter, the models, a worker of `process-engine-worker` and the tests. [Its README](examples/README.md) lists every difference to the original: a change to a ported file goes into that
  list or is not made. `docker-compose.yaml` names the pinned engine image. Nothing here is published. `-DskipExamples` leaves the modules out of a build.
- `examples/quickstart`: the project of the quickstart, and the only one here that is built as an application outside this repository is: it has Spring Boot's parent and our BOM, and it is no module of this build. `bin/run-quickstart.sh` builds it. The quickstart shows its files in full and the testing page its tests, so a change to one goes onto the page as well.
- `docs`: the pages for whoever uses the adapter, `quickstart-zenbpm.md`, `reference-zenbpm.md` and `testing-zenbpm.md`, and beside them the plan and the architecture.
- `DECISIONS.md`, `GAPS.md`: the logs (section 5).

A module only depends on modules below it: starter and testing on core, core on client. `zenbpm-test-container` depends on
no module of the adapter, so that client and core can use it in their tests. Engine calls belong in the client, the
translation between API and engine in core, Spring in the starter. Client and core use no Spring type, no static state
and no reflection beyond Jackson's.

## 3. Building and testing

```bash
bin/build-engine-image.sh                                      # once per engine pin; takes some minutes
./mvnw clean verify                                            # everything: unit tests, engine tests, conventions
./mvnw clean verify -DskipExamples                             # without the examples
./mvnw -pl engine-adapter/adapter-testing clean test           # the conventions alone
./mvnw -pl engine-adapter/zenbpm-core -am clean verify         # one module with what it needs
./mvnw -pl engine-adapter/adapter-testing clean test -Dtest=SourceFileConventionsTest                  # one test class
./mvnw -pl engine-adapter/zenbpm-core -am clean verify -Dit.test=SomeIT -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

`-am` builds the modules a module depends on. Without it Maven would look for them in the local repository, where they
are not installed.

**Everything runs on Java 21 and is built on JDK 21 or newer** (decision 45). An older JDK is refused at the start. CI runs
`./mvnw clean verify -U -B -ntp` on JDK 21 in the check `build`. The build refuses bytecode, JDK API and dependencies that need a
newer Java than 21, whatever JDK it runs on.

- `*Test` is a unit test (Surefire), `*IT` a test against a running engine (Failsafe). Both fail the build.
- A test method returns nothing. JUnit leaves out one that returns a value, as an expression body easily does, and the build fails on it.
- CI makes the image of the engine with the action `.github/actions/engine-image`, for `Checks` and for `Release`.
- After the build CI runs `bin/run-example.sh`, on the jar of that build: compose file, application, the requests of `simple-process-demo.http`, and the question whether the instances have ended. It takes a minute and a half, and `EXAMPLE_PORT`, `ZENBPM_REST_PORT` and
  `ZENBPM_GRPC_PORT` give it other ports.
- Then CI runs `bin/run-quickstart.sh`, which takes a little more than a minute. This build and the examples have the versions of the root POM; an application has those of its Spring Boot, which are older for JUnit, Kotlin and Awaitility. Only the
  quickstart shows whether the artifacts work with them.
- `-DskipTests` leaves out the unit tests alone. Failsafe has a switch of its own for the engine tests, so leaving out both takes `-DskipTests -DskipITs`.
- No test is skipped but the known exclusion of the contract suites. CI runs `bin/list-skipped-tests.py` after the build, which fails for any other.
- `ReleaseScriptTest`, `PublishSnapshotsTest` and `PublishedArtifactsTest` run the scripts in `bin/` as they are, so a build needs bash, git, jq, Python 3, `gpg`, `zip`, `unzip` and the GNU versions of coreutils, `find` and `sed`.
- What the engine does is tested against the real engine, never against a mock. Without Docker those tests fail; they
  are not skipped.
- `ZenBpmEngineContainer.shared()` is one engine for the whole test JVM, and nothing cleans it. Every test uses its own process
  ids, message names and business keys, and does not stop that engine.
- A test that stops or restarts the engine, or moves its timers, creates a `ZenBpmEngineContainer` of its own. `restart()` keeps
  the data and changes the ports; a client that has to find the engine again connects through a `TcpRelay`. Only the tests of `zenbpm-testing` move the timers of the shared engine: their JVM has an
  engine for itself and runs one test at a time. Do not switch on JUnit's parallel execution there.
- In `zenbpm-core`, `EngineUnderTest` is the shared engine with the client and the `EngineCommands` on it. The client is mocked in unit tests only. For service tasks,
  `ApplicationUnderTest` is one application instance on that engine, and `DeliveryUnderTest` the delivery with a mocked client and stream, for what an engine does not do
  when a test wants it to. For user tasks these are `UserTaskApplication`, whose test says when it looks, with `LaggingEngine` in front of the engine for old and missing
  answers, and `ListedTasks`, the job list of a mocked client.
- In the starter, `starterContext(...)` has the beans of an application without starting its lifecycle, and `ApplicationOfTheTest.start(...)` is an application on the shared engine as it is started in production. `ApplicationJvm` runs one in a JVM of its own, for what
  depends on all threads or on the class path. Close each application in the test that opened it. The starter logs through Logback, so its tests read the log with Spring Boot's `CapturedOutput`.
- In `zenbpm-testing`, `processTest(...)` runs a test in the context a test class of an application gets, and closes it. `SharedEngine` sees the engine past the module. An operation that moves an instance goes through `EngineAtRest`, so a test asserts right behind it; without that it passes on some runs only. `FakeEngine` answers what no engine shows when a test wants it to. An assertion needs a test where it fails, with the text a person reads; give that test the setting `SOON`. The runners of the contract
  suites are in the package `contract`, their models in `src/test/resources/contract/zenbpm`. A model there says what it leaves out and hides no gap.
- A new method of `ZenBpmRestClient` needs an entry in `ClientCalls`, the table the tests run over all calls, and an engine test;
  `ZenBpmRestClientTest` fails without them. `RecordedAnswersIT` says how to record the engine's answers after the pin moved.
- `-Dzenbpm.image=` and `-Dzenbpm.commit=` run the tests against another engine, in a build that contains `zenbpm-test-container`
  (`-am`).
- JaCoCo writes a report per module to `target/site/jacoco`. Nothing is gated on it.

## 4. Conventions

- Kotlin with two spaces, constructor injection, expression bodies for simple functions, no wildcard imports.
- Loggers are private and top-level: `private val logger = KotlinLogging.logger {}`. A message carries an id of the form
  `PROCESS-ENGINE-ZENBPM-nnn`, as in `logger.warn(e) { "PROCESS-ENGINE-ZENBPM-007: ..." }`. An id is never used for a second message,
  also not when the first one is gone: look into the history before you take a number that is free. `LogMessageConventionTest` checks
  the ids and their ranges:

  | Module | Ids |
  |---|---|
  | `zenbpm-client` | 001 to 099 |
  | `zenbpm-core` | 100 to 399 |
  | `zenbpm-spring-boot-starter` | 400 to 499 |
  | `zenbpm-testing` | 500 to 599 |
- A command of the API runs through `EngineCommands.execute`. What is wrong with the command itself belongs into `prepare`, which throws to the
  caller; what fails later fails the future (decision 41). An API gets the client from there only, so that no call misses its repetition.
- Name a class after the API or behaviour it adapts: `Impl`, `Delivery`, `Binding`, `AutoConfiguration`, `Properties`.
- Comments say why, not what. They cite nothing a later change can invalidate: no story, no issue, no person.
- Kotlin goes to `src/main/kotlin` and `src/test/kotlin`, Java to `src/main/java` and `src/test/java`. Both are compiled for Java 21.
- What is published stands on its own: the flatten plugin takes the parent, the tests and the build out of each POM and writes the versions in. Look at `target/.flattened-pom.xml` after a change to a POM. A module that is not
  published sets `maven.deploy.skip`, and one that is goes into `bin/published-artifacts.sh`.
- The version of all modules is `revision` in the root POM. It is always a snapshot, and a release gets its version from the tag (decision 52).
- A script a release needs goes into the paths of `.github/workflows/release.yml`; `ReleaseWorkflowTest` asks for it. No other job may be named `build`: the ruleset of `main` requires the check of that name.
- Do not run Maven's `deploy` yourself. `bin/stage-artifacts.sh` puts what it would upload into a folder, with the javadoc jars (`-Djavadoc`).
- Versions are managed in the root POM. A module that imports a BOM of its own, as the starter does with Spring Boot's, imports
  the root's BOMs in front of it; Maven would prefer the module's otherwise.
- The root POM declares no `<dependencies>` and a module no `<resources>`; both have their reason beside them.

Every Kotlin and Java file starts with one of four headers. `SourceFileConventionsTest` fails the build on any other
beginning, and on a wildcard import.

Written here:

```kotlin
/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
```

Ported from the Camunda 8 adapter, whose files carry no header themselves:

```kotlin
/*
 * Copyright 2024 Holisticon AG
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from bpm-crafters/process-engine-adapters-camunda-8, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
```

Ported from the VanillaBP adapter, from a file whose header names the MIT licence:

```kotlin
/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
```

Ported from the VanillaBP adapter, from a file whose header names Phactum:

```kotlin
/*
 * Copyright 2026 Phactum Softwareentwicklung GmbH
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, adapted there from vanillabp/camunda8-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
```

A file of another origin needs a header of its own in the check, and its origin in `NOTICE`.

Every `.bpmn` file carries its diagram, and `ModelConventionTest` holds it to that. After writing or changing a model by hand run
`bin/add-bpmn-diagram.py <file>`. Give each flow node its `<bpmn:incoming>` and `<bpmn:outgoing>`: the engine follows those and not the `sourceRef` of the sequence flows. A
model without them deploys, and its instance fails at the start event (tried on 2026-12-29 at the pinned commit). The same test
refuses such a model.

## 5. Working agreements

- **The decision log is binding.** Read [DECISIONS.md](DECISIONS.md) before changing behaviour. Code cites a decision in
  this form and no other: `see decision 36 in the repository's DECISIONS.md`. The entry has to exist. `CitationConventionTest`
  fails the build otherwise, and on a gap, story, epic, question or issue cited in a source file. Documents may use the shorthands of the
  plan.
- **[GAPS.md](GAPS.md) holds what the engine does not carry.** A row enters with the test that measures it, and gets an entry under "Deviations" on the reference page.
- **A decision is replaced only after asking the owners.** The old entry stays and names its successor; the new one takes
  the number after the highest in use, in `DECISIONS.md` or in the draft it came from. Numbers are never reused.
- **A claim about behaviour names its test.** That holds for documentation, for a gap and for a decision that says what
  the engine or the adapter does.
- **The pages for users are held to the code** by `PagesConventionTest`: properties and settings with their defaults, the calls to the engine, the open gaps, the tests they name, the files of the quickstart, the versions the README and the quickstart name, their links. Whether a test proves the sentence in front of it, only a reader finds out. A link that leaves these
  pages is an address on GitHub in full, because the site of the Process Engine API takes the pages alone. They name no decision, epic or story.
- Before editing, look for the usages, tests and wiring of the same thing. Keep a change in the module it belongs to.
- Prefer an explicit failure to a guess. A command that failed is reported as failed.
- See a new guard fail once: switch it off, or break what it guards, and restore it.
