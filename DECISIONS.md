# Decisions

The decisions several places in this repository rely on. The code cites them as
`see decision N in the repository's DECISIONS.md`.

- The numbers were handed out by the draft of the plan, [docs/architecture/02-design-decisions.md](docs/architecture/02-design-decisions.md).
  An entry moves here under its number with the first story that relies on it, so numbers are missing here until then.
- A new decision takes the number after the highest one in use, here or in the draft. A number is never reused.
- An entry that no longer holds is not edited away. It stays, with a line that names its successor.

## Foundation

### 1. The adapter is written in Kotlin for JVM 17 and built with Maven

*Superseded in part by 43 on 2026-12-29: the starter, the testing module and the examples need JVM 21. The rest holds.*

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

### 37. The build has its own root POM and no parent

The bpm-crafters adapters inherit `dev.bpm-crafters.maven.parent:maven-parent`, which carries the Kotlin setup and
that organisation's release configuration. This adapter is released by pbinitiative, so its root POM copies what it
needs of the Kotlin, JaCoCo and dependency-management setup and inherits nothing: the release configuration is its
own, and upgrades arrive on its own schedule.

Three things differ from that parent on purpose. The root POM declares no `<dependencies>`, because they would become
dependencies of every published artifact. Failsafe's `verify` goal is bound, so a failing `*IT` fails the build. The
compiler plugin `spring` is on in the starter only, and `no-arg` nowhere.

### 43. The client, the core and the test container run on JVM 17; the starter, the testing module and the examples need JVM 21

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
