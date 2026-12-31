# Epic 01: Foundation

**Goal.** A repository in which the following epics can be built and proven: a build, conventions, CI, an engine
that tests can start, and the two logs.

**Done when.** `./mvnw verify` builds every module on JDK 17 and 21, a test reads the status of the pinned engine
from a container, and `DECISIONS.md` and `GAPS.md` exist in the repository root.

**Answered on 2026-12-29.**

- *The build: met on JDK 21, and on JDK 17 for every module that can run there.* `./mvnw clean verify` builds all eight projects on
  JDK 21. On JDK 17 it builds six and leaves out `zenbpm-spring-boot-starter` and `zenbpm-testing`, whose bpm-crafters
  dependencies are compiled for Java 21. "Every module on JDK 17" cannot be met with the versions the plan pins (decision 43
  in `DECISIONS.md`, question 19). Run by hand on Temurin 17 and on JDK 21; in CI the jobs `build` and `build on Java 21` prove it.
  *Since E03 every module needs JDK 21 (decision 45): `build` builds all of them on it, and `build on Java 21` is gone.*
- *The status of the pinned engine: met.* `ZenBpmEngineContainerIT`, "the engine reports the pinned commit".
- *The logs: met.* Both files exist, and `CitationConventionTest` holds the first to the sources.

**Contract references.** D1, D2, D3, D6, D33, D35, D36, D37. Questions 9, 10, 11.

## F1.1 Repository and build

### S1.1.1 Root build and modules

- [x] **Depends on:** nothing. The coordinates are settled (D2; answer to question 11). The root POM is the project's own and has no parent (D37; answer to question 10).

**Instructions**

1. Create the root `pom.xml` with the module tree of D3: `engine-adapter/zenbpm-client`, `engine-adapter/zenbpm-core`, `engine-adapter/zenbpm-test-container`, `engine-adapter/zenbpm-testing`, `engine-adapter/zenbpm-spring-boot-starter`, `engine-adapter/adapter-testing`, `bom`; `examples` in a profile, as in the Camunda 8 adapter.
2. Take the Kotlin, JaCoCo and dependency-management setup from `process-engine-adapters-camunda-8/pom.xml`. Pin `process-engine-api` 1.8, `process-engine-api-lifecycle-spring-boot` and `process-engine-api-testing` to the versions that adapter uses.
3. Add the Maven wrapper.

**Tests**

- `./mvnw verify` succeeds with empty modules.
- The effective POM of each published module has the coordinates of D2.

**Notes of 2026-12-29** (decided by the Implementor unless they say otherwise)

- *Not every module can run on JVM 17.* The lifecycle and testing artifacts this story pins are compiled for Java 21. The
  modules that need them are built on JDK 21 and later only (decision 43 in `DECISIONS.md`, question 19). Checked by
  reading the class files of the artifacts on Maven Central. *No longer so since E03: the maintainer answered question 19 with
  Java 21 for every module (decision 45).*
- *No `examples` profile yet.* The folder has no module before E10, and an empty aggregator proves nothing. S10.1.1 adds it,
  with JVM 21. *Added on 2026-12-31.*
- *The root POM has no `<dependencies>`*, unlike the Camunda 8 adapter's: they would be dependencies of every published
  artifact, the BOM included.
- *The version is `2026.12.1-SNAPSHOT`*, in the form the bpm-crafters adapters use. S11.2.2 decides the scheme.

**Evidence.** `./mvnw clean verify` succeeds on the empty tree of eight projects. `help:effective-pom` shows group
`org.pbinitiative.zenbpm` and `process-engine-adapter-zenbpm-<module>` for each. Tried in a copy, each fails the build:
`Thread.ofVirtual()` in the client, in Kotlin and in Java (without `-Xjdk-release` the Kotlin one compiles);
`process-engine-api-lifecycle-spring-boot` as a dependency of core; a failing `*Test`; a failing `*IT`.

### S1.1.2 Conventions, licence headers and `AGENTS.md`

- [x] **Depends on:** S1.1.1. The licence is Apache-2.0 (D36; answer to question 9).

**Instructions**

1. Add `LICENSE` (Apache-2.0), a `NOTICE` file and a header check for Kotlin and Java sources. `NOTICE` says that `api.yaml` and `zenbpm.proto` are copies of interface files of the ZenBPM engine, which is under the AGPL or an enterprise licence, and that the Process Builders Initiative distributes the two copies and the classes generated from the proto here under Apache-2.0 (D36). Package `LICENSE` and `NOTICE` into `META-INF` of every published jar. Exempt the generated classes from the header check.
2. Write `AGENTS.md` after the Camunda 8 adapter's: overview, folder structure, patterns, conventions, working agreements. Add the rules of D35: what code may cite, how a decision is replaced, that a behaviour claim names its test.
3. Add the Kotlin code style of the Camunda 8 adapter (two spaces, no wildcard imports).

**Tests**

- The build fails on a source file without a header.
- Every published jar has `META-INF/LICENSE` and `META-INF/NOTICE`.

**Notes of 2026-12-29** (decided by the Implementor)

- *The header check is a test, `SourceFileConventionsTest` in `adapter-testing`, not a plugin.* There are four allowed
  headers, one per origin (written here; ported from the Camunda 8 adapter; ported from the VanillaBP adapter; ported from
  a file there that is itself adapted from `vanillabp/camunda8-adapter`). A plugin compares with one text or needs a file
  set per origin that somebody has to keep. The same test refuses wildcard imports and holds the headers shown in `AGENTS.md`.
- *The jars are checked by the build of each module*, with Ant's `<fail>` in the phase `verify`, and not by a test: a test
  that reads every jar would have to run in a module after all the others.
- *The filtered resources of all modules are in `src/main/resources-filtered`*, configured once in the root POM. A module
  that declares `<resources>` of its own would drop `LICENSE` and `NOTICE`.

**Evidence.** `SourceFileConventionsTest` (12 tests). Tried in a copy, the build fails on a Kotlin file without a header, on one
with the MIT header, on a module with its own `<resources>`, and without `NOTICE` in the root POM's resources. Mutants, all
killed: header check off; header allowed anywhere in the file; wildcard check off; an empty repository accepted; Java files
left out; build output read.

### S1.1.3 CI

- [~] **Depends on:** S1.1.1.

**Instructions**

1. A workflow for pull requests and the main branch: `./mvnw clean verify -U -B -ntp` on JDK 17 and JDK 21. Docker is needed from S1.2.1 on.
2. A nightly workflow that runs the engine tests against the `dev` image and may fail without failing the repository's status. That image follows the engine's `main`: add the workflow when `main` contains the pinned changes (D6).
3. Dependency updates for Maven and Actions; the engine pin is moved by hand (D6).

**Tests**

- A pull request shows both JDK jobs.

**Notes of 2026-12-29**

- *The workflow is `Checks`* with the jobs `build` (JDK 17, the check the ruleset of `main` requires) and `build on Java 21`,
  as the maintainer decided. Both run the same command. JDK 17 leaves out the starter and the testing module (decision 43),
  so only `build on Java 21` proves them. A third job lints the workflows. *Since E03 `build` runs on JDK 21 and builds
  everything, and `build on Java 21` is gone (decision 45). Instruction 1 and the test above are to be read that way.*
- *Left, for a later epic: the nightly workflow against the `dev` image.* It waits until the engine's `main` contains the
  pinned commit, and so does `bin/resolve-latest-engine.sh`.
- *Left, for the maintainer: Dependabot's limit.* `open-pull-requests-limit` is 0 for Maven and Actions until the first
  release; the maintainer raises it then. *Since E11 both are in [Before the first release](../releasing.md#before-the-first-release).*
- *The test itself was met by the pull request of this epic*: run 52551854935 of pull request 2 shows both jobs.

**Evidence.** `actionlint` 1.7.12 passes. The command of the workflow was run by hand on Temurin 17 and on JDK 21: the first
builds six projects, the second eight.

## F1.2 The engine under test

### S1.2.1 Engine pin and container

- [x] **Depends on:** S1.1.1.

**Instructions**

1. Put `zenbpm.version`, `zenbpm.commit` and `zenbpm.image` into the root POM, with the values in [../README.md](../README.md). While the pin is a commit without a published image, `zenbpm.image` is the local tag `zenbpm:<first 12 characters of the commit>`.
2. Write `bin/build-engine-image.sh`: fetch the engine at `zenbpm.commit` into a temporary folder and build that tag with the engine's `make docker-build-local`, passing `BUILD_COMMIT`, `BUILD_BRANCH` and `LOCAL_DOCKER_IMAGE`; do nothing when the tag exists. CI runs it before the tests and caches the image by the commit (D6). It goes away when the pin is a release.
3. Port `EngineUnderTest` from `zenbpm-vanillabp-adapter/engine-test-support` into `zenbpm-test-container` as `ZenBpmEngineContainer`. The module depends on no other module of the adapter, so that client and core can use it in their tests (D3): the image from a build property, `REST_API_ADDR`, `GRPC_API_ADDR`, `CLUSTER_RAFT_BOOTSTRAP_EXPECT=1`, `POLL_TIMER_DELAY_SECONDS=1`, `CLUSTER_ENGINE_TEST_MODE=true` (D33), wait for `/system/health/ready`.
4. Start it once per test JVM. A test that stops the engine or cuts its connection takes a container of its own, reached through a port of `TcpRelay` (`zenbpm-vanillabp-adapter/core/src/test/.../client/TcpRelay.java`), which is ported into the same module: a restarted container gets new ports, and the client must find it at the old address.
5. Allow `-Dzenbpm.image=` and `-Dzenbpm.commit=` to override the pin from the command line.

**Tests**

- On a machine without the image, the build script produces an engine that reports the pinned commit.
- A test reads `/system/status` and asserts the pinned commit. `git.commitId` holds its first 12 characters; `build.version` says `v1.11.0` for the branch too and proves nothing.

**Notes of 2026-12-29** (decided by the Implementor)

- *The package is `...adapter.testcontainer`*, not `testing` as in the architecture's list: `zenbpm-testing` uses that one, and one
  package in two jars is a trap for whoever turns them into modules.
- *`restart()` keeps the container.* Testcontainers' `stop()` and `start()` create a new one without the data. Measured: the
  restarted engine has its definitions, instances and jobs, and Docker gives it new ports.
- *A fresh engine is started up to three times*, for the boot timeout the VanillaBP adapter has seen now and then. The wait for
  readiness notices an engine that has ended; the one of Testcontainers would wait for its whole timeout.
- *A missing local image is reported at once* and names the script. Testcontainers would ask Docker Hub for `zenbpm`.
- *The image may have a tag or a digest.* `EngineUnderTest` accepts a digest only, which a local image does not have.
- *Without Docker the engine tests fail.* `EngineUnderTest` skips them; tried with the Docker socket hidden.
- *Reading JSON is left to the tests* (`json(path)` of `EngineUnderTest` is not ported), so that the module does not choose the
  JSON library. The engine's log is under the logger `zenbpm-engine` (its `EngineLog`).
- *`bin/add-bpmn-diagram.py` is ported* with the first model.
- *Found:* a model whose flow nodes lack `<bpmn:incoming>` and `<bpmn:outgoing>` deploys, and its instance fails at the start event
  (`TFlowNode` in `zenbpm/pkg/bpmn/model/bpmn20/core.go` reads the flows from there).
  `AGENTS.md` says so to whoever writes the next model.

**Evidence.** `EnginePinTest` (20), `TcpRelayTest` (5), `ZenBpmEngineContainerIT` (7), `EngineRestartIT` (2). The script built the pin
under another tag in two minutes, and `ZenBpmEngineContainerIT` passed on that image (`-Dzenbpm.image=`); with the commit of
v1.11.0 in `-Dzenbpm.commit=` it fails. Mutants, all killed: test mode off; no check for the local image; end of the engine not
noticed; no wait for readiness; ports of before the restart; a new container instead of a restart; state kept after `stop()`;
malformed or unfiltered pins accepted; relay without the wait for its accept loop; a cut that leaves connections open; bytes
passed on while swallowing; the old target after `restoreTo`; the client's connection kept open when the engine is gone.

### S1.2.2 Contract copies

- [x] **Depends on:** S1.2.1.

**Instructions**

1. Copy `openapi/api.yaml` and `pkg/zenclient/proto/zenbpm.proto` from the engine at that commit into `zenbpm-client`. Start each copy with comment lines that name the commit and image it came from and say that the copy is under Apache-2.0 here (D36). The VanillaBP adapter's copies show the form; theirs name MIT.
2. Port `bin/check-engine-copies.sh`, and `bin/resolve-latest-engine.sh` once the pin is a release again, from the VanillaBP adapter. The check allows two differences: the leading comment lines, and the `java_package` line of the proto.
3. Describe in the README how the pin is moved, and how the image is built.

**Tests**

- The check script passes on the copies and fails when one line of a copy is changed.

**Notes of 2026-12-29**

- *The script is a step of CI and not of the Maven build*, because it reads the engine's files from GitHub. D4 in the draft says
  "a script fails the build"; the entry in `DECISIONS.md` says how it is. Decided by the Implementor.
- *`EnginePinConventionTest` is added*, a port of the VanillaBP adapter's `EnginePinTest`: moving the pin in the POM alone fails
  the build, as long as a copy or the README names the old one.
- *Neither copy is packed into a jar yet.* S2.2.1 generates the classes from the proto.
- *Left until the pin is a release:* `bin/resolve-latest-engine.sh`.

**Evidence.** The script passes on the copies. In a scratch copy it failed on a changed line of `api.yaml`, a comment added inside
it, a changed line of the proto, a missing, a doubled and another `java_package`, a pin on another commit, and a POM without a
commit; it passed on another comment line at the beginning. `EnginePinConventionTest` (6);
mutants, all killed: commit not compared; image not compared; README left out; an old value accepted beside the new one.

## F1.3 The logs

### S1.3.1 `DECISIONS.md` and `GAPS.md`

- [x] **Depends on:** S1.1.2.

**Instructions**

1. Create `DECISIONS.md` with the header rules of D35 and the entries stories of this epic rely on (1, 2, 3, 4, 6, 33, 35, 36, 37), copied from the draft and adjusted to what was built.
2. Create `GAPS.md` with the table header and no rows; a row enters with the story that measures it.
3. State in both files that numbers follow the drafts in `docs/architecture/` and are never reused.

**Tests**

- A convention test fails when a decision number cited in the sources is missing from `DECISIONS.md`.

**Notes of 2026-12-29** (decided by the Implementor)

- *`DECISIONS.md` came with S1.1.1 and grew with the stories*, so that no commit holds a citation without its entry. It has the
  entries this story names and 43. What an entry says about later epics is marked as planned in it.
- *The convention test refuses more than the story asks*: a citation in another form, a gap, story or question cited in a source
  file, and a number the log gives twice. It reads Kotlin, Java, POMs, scripts, workflows and property files, and of the two
  engine copies the comment lines at the beginning. Documents are not read; they use the plan's shorthands.
- *`GAPS.md` has one column more than the draft's table*, "Measured by", for the test D35 asks for.

**Evidence.** `CitationConventionTest` (29 tests). Mutants, all killed: a missing entry ignored; another form ignored; a doubled
number ignored; an empty repository accepted; wrapped citations not seen; the engine copies read whole, or not at all;
workflows, POMs or scripts left out. A citation of decision 5 put into the root POM fails the build.

## Answers to the reviews of E01, 2026-12-29

Three independent reviews read the epic at its last story. They found no blocker. Every finding was checked again before it was
fixed; all of them held.

- *Java sources were skipped silently.* The root POM set `src/main/kotlin` and `src/test/kotlin` as the only source folders, as the
  bpm-crafters parent does, so a class or a test in Maven's own folders for Java was neither compiled nor run, and the build was
  green. The setting is gone; the Kotlin plugin adds its folders itself. Tried in a copy: a Java class is in the jar, a failing Java
  test fails the build, and so does `Thread.ofVirtual()` in `src/main/java`.
- *A cut of `TcpRelay` could hang.* An engine that leaves a connection unanswered held the thread the cut waits for, and the open
  connections stayed open. Each connection attempt now has a thread of its own, and the cut ends it. Test: "a cut does not wait for a
  connection the engine leaves unanswered".
- *Connections opened while the relay swallows were kept* after the client had closed them. Test: "a connection opened while the
  relay swallows is let go when the client closes it". Both faults are in the original as well.
- *A waiting run on `main` could be dropped* by the next push, because GitHub keeps one waiting run per concurrency group. Each run
  on `main` is now a group of its own.
- *The test of an engine that ends at once depended on some 50 ms*, and failed in 2 of 30 runs under load. The engine of that test now
  ends after three seconds; six of six runs passed with twice as many busy threads as processors.
- *In the starter, Spring Boot's BOM decided the versions of Kotlin (2.3.21) and JUnit (6.0.3).* The starter imports the root's BOMs in
  front of it; its effective POM now names 2.4.21 and 6.1.3.
- *The citation check let "story", "epic", "issue" and plurals pass.* The patterns cover them.
- *A test moved the timers of the shared engine.* It is now part of `EngineRestartIT`, which has an engine of its own.
- *Three rules had no test.* `SourceFileConventionsTest` refuses the switch that skips tests without Docker. The new
  `ModelConventionTest` holds every model to its diagram and to `incoming` and `outgoing`.
- *`restart()` read the new ports once.* It now repeats that until they are mapped, as Testcontainers does. Nobody has seen it fail,
  so no test shows the difference.
- *Decision 36 promised the header check for every source file.* It is for Kotlin and Java, and the entry says so.

Mutants, all killed: the attempt on the accepting thread; an attempt the cut does not know; no reading while swallowing; connections
left open by the cut; no wait for the accepting thread; each of the seven rules of the model check; the three new citation patterns;
the check for skipped tests.

`TZ=Etc/UTC ./mvnw clean verify` on JDK 21 (eight projects) and on Temurin 17 (six): green, 27 unit tests and 8 engine tests in
`zenbpm-test-container`, 64 tests in `adapter-testing`, none skipped.
