# Process Engine Adapter ZenBPM

An implementation of the [bpm-crafters Process Engine API](https://github.com/bpm-crafters/process-engine-api)
for the [ZenBPM](https://github.com/pbinitiative/zenbpm) process engine.

**Status: under construction, nothing is released.** The build, the conventions, the tests' engine and the client that
talks to ZenBPM are there, and of the Process Engine API the deployment of BPMN and DMN models, the start of a process by definition,
at an element and by message, the correlation of messages, the evaluation of decisions, service tasks (subscribing to them, completing them, failing them,
and ending them with a BPMN error) and user tasks (subscribing to them, completing them, ending them with a BPMN error, and
changing their assignee and payload). A [Spring Boot starter](#using-it-with-spring-boot) brings all of that into an application, a [testing module](#testing-a-process) runs process tests on it, and an [example application](examples/README.md) shows both. What is built when stands in the [roadmap](docs/plan/00-roadmap.md), the analysis and
the architecture in [docs/README.md](docs/README.md), why things are as they are in [DECISIONS.md](DECISIONS.md), and what
the engine does not carry in [GAPS.md](GAPS.md).

| | |
|---|---|
| Home | `github.com/pbinitiative/process-engine-adapters-zenbpm` |
| Process Engine API | 1.8 |
| ZenBPM | an unreleased commit, see [Supported engine](#supported-engine) |
| Language | Kotlin |
| Java | 21 or newer |
| Runtime | Spring Boot first; Quarkus later |
| Modelled on | [process-engine-adapters-camunda-8](https://github.com/bpm-crafters/process-engine-adapters-camunda-8) |
| Sibling | [zenbpm-vanillabp-adapter](https://github.com/pbinitiative/zenbpm-vanillabp-adapter) |

## Using it with Spring Boot

Nothing is published yet, so this works with a version you built yourself. It needs Spring Boot 4.

```xml
<dependency>
  <groupId>org.pbinitiative.zenbpm</groupId>
  <artifactId>process-engine-adapter-zenbpm-spring-boot-starter</artifactId>
  <version>${zenbpm-adapter.version}</version>
</dependency>
```

The smallest configuration, with an engine on `localhost:8080` (REST) and `localhost:9090` (gRPC):

```yaml
dev:
  bpm-crafters:
    process-api:
      adapter:
        zenbpm:
          enabled: true
          service-tasks:
            delivery-strategy: SUBSCRIPTION
          user-tasks:
            delivery-strategy: SCHEDULED
```

The application then injects `StartProcessApi`, `DeploymentApi`, `TaskSubscriptionApi` and the other interfaces of the Process Engine API. [The reference page](docs/reference-zenbpm.md) has
every property, what each API does and where ZenBPM differs from what the API promises.

- **Start.** The application waits for the engine for a minute (`engine.startup-wait`) and does not start without it. Tasks are delivered from the lifecycle's phase `RUNNING` on. While it waits, the web server
  runs already, and Spring Boot's `liveness` and `readiness` are down. Give a pod a startup probe that allows for more than `engine.startup-wait`, or a liveness probe restarts it before the wait is over.
- **End.** Handlers and commands that run have `service-tasks.shutdown-grace` to finish, 20 seconds. The end can take seven seconds more, which fits the 30 seconds Kubernetes gives a pod. **With a web server it may not:** Spring Boot ends that one only
  afterwards, and gives the requests it still serves 30 seconds more (`spring.lifecycle.timeout-per-shutdown-phase`). Shorten one of the two, or raise `terminationGracePeriodSeconds`.
- **Without a web server** the application stays alive as long as the adapter delivers tasks to it. With delivery strategies of your own, set `spring.main.keep-alive=true`.
- **Health.** With Spring Boot's actuator there is a health contributor `zenbpm`, which is down when the engine takes no calls. It is in no health group by itself. Add it to `readiness` if the application should get no requests without its engine, and
  leave it out of `liveness`.
- **Tests.** Spring pauses a test context when another one is used, and its deliveries do not come back. Test classes that need them set `spring.test.context.cache.pause=never` in `src/test/resources/spring.properties`. A test without an engine sets `enabled` to `false`. Then there is no `StartProcessApi`
  and no other API either, so the test brings those the application injects, for example with `@MockitoBean`.

Why it is that way stands in decisions 30, 47 and 48 of [DECISIONS.md](DECISIONS.md).

## Testing a process

`process-engine-adapter-zenbpm-testing` runs the engine-neutral process tests of [process-engine-api-testing](https://github.com/bpm-crafters/process-engine-api-testing) on ZenBPM. Add it with the scope `test`, together with `process-engine-api-testing-jgiven`. The qualifier is all a test says of the engine:

```kotlin
@UseProcessTestInitializer(qualifier = "zenbpm")
class ApprovalTest : ProcessScenarioTest<ApprovalActions, ApprovalAssertions>() {

  @Test
  fun `an approval ends when the clerk has approved`() {
    given {
      processIsDeployed("approval.bpmn")
    }
    whenever {
      processIsStartedByDefinition("approval", mapOf("amount" to 100))
      userTaskIsCompleted("approve", mapOf("approved" to true))
    }
    then {
      processIsFinished()
      processHasPassedInOrder("start", "approve", "end")
    }
  }
}
```

The first test starts the engine in a container, which all tests of the JVM share, so Docker has to run. At its end a test cancels the instances it started. `timePasses` moves the timers of the whole engine: do not run such tests in parallel. [docs/testing-zenbpm.md](docs/testing-zenbpm.md) has the settings, what a test has to know, and
which scenario of the API's contract suites the adapter leaves out.

## Building

```bash
bin/build-engine-image.sh   # once per engine pin, takes some minutes
./mvnw clean verify
```

The tests start the engine in a container, so Docker has to run. The build needs JDK 21 or newer and refuses an older one;
CI builds on 21. [AGENTS.md](AGENTS.md) describes the modules, the conventions and how to run a single test.

## Supported engine

The adapter is written and tested against exactly one build of the engine and promises nothing for another.

| | |
|---|---|
| Commit | `a1c174fe0ba20c19ae63fa77334af8fe79d8f7a2` of [pbinitiative/zenbpm](https://github.com/pbinitiative/zenbpm), branch `feature/process-engine-api-enablement` |
| Release | none contains it yet. The adapter is not released before one does. |
| Image | `zenbpm:a1c174fe0ba2`, a local tag: no registry has it |

The engine built from that commit reports the version `v1.11.0`, which is the last release and not this build. What
identifies it is `git.commitId` in the answer to `GET /system/status`.

**Building the image.** `bin/build-engine-image.sh` fetches the engine's source at the pinned commit from GitHub, builds it
with the engine's own Makefile and tags it. It needs git, make and Docker, and does nothing when the tag exists. CI does the
same and caches the image. `bin/build-engine-image.sh <commit> <tag>` builds another commit.

**Trying another engine.** `./mvnw clean verify -Dzenbpm.commit=<full commit> -Dzenbpm.image=<image>` runs the tests against it.

**Moving the pin.** The pin is moved by hand, in one commit:

1. In the root `pom.xml`, set `zenbpm.commit`, `zenbpm.branch`, `zenbpm.image` (`zenbpm:` and the first 12 characters of the
   commit) and `zenbpm.version` (what the engine reports).
2. Run `bin/build-engine-image.sh`.
3. Copy `openapi/api.yaml` and `pkg/zenclient/proto/zenbpm.proto` of that commit over
   `engine-adapter/zenbpm-client/src/main/zenbpm/api.yaml` and `engine-adapter/zenbpm-client/src/main/proto/zenbpm.proto`. Keep
   the comment lines the copies start with, and the line `option java_package` below `go_package` in the proto.
4. Name the new commit and image in those comment lines and in the table above, and the image in
   `examples/java-zenbpm/docker-compose.yaml`.
5. Run `bin/check-engine-copies.sh`, which compares the copies with the engine's files on GitHub. Read what changed in them.
6. Run `./mvnw clean verify`. It fails where the engine reports another commit, or where a copy, this section or the compose file
   still names the old one.

When a release of the engine is pinned, its published image goes into `zenbpm.image` by digest, and
`bin/build-engine-image.sh` is no longer needed. For the example, take `pull_policy: never` out of the compose file then, and the first command out of
[its README](examples/README.md#running-it).

## What the adapter will offer

- Deploying BPMN and DMN resources.
- Starting a process by definition key, at an element, and by message.
- Correlating messages.
- Subscribing to service tasks, completing them, failing them, and ending them with a BPMN error.
- Subscribing to user tasks, completing them, ending them with a BPMN error, and changing their assignee and payload.
- Evaluating decisions, also those whose result is a list or a single value.

## What it will not offer, because the engine has no counterpart

- Signals.
- Tenants. A tenant passed to the adapter is accepted and ignored.
- Candidate users and groups, due dates and follow-up dates on user tasks.

Each of these is a row in [docs/architecture/03-deviations-and-gaps.md](docs/architecture/03-deviations-and-gaps.md),
with the engine change that would close it.

## Licence

Apache License, Version 2.0, see [LICENSE](LICENSE). [NOTICE](NOTICE) names the projects parts of the code are ported from.
