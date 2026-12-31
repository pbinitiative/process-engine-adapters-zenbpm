# Process Engine Adapter ZenBPM

Runs an application written with the [bpm-crafters Process Engine API](https://github.com/bpm-crafters/process-engine-api) on the process engine
[ZenBPM](https://github.com/pbinitiative/zenbpm). The application names no engine: it deploys processes and decisions, starts instances, correlates messages, evaluates decisions, and works on service tasks and user tasks through the
interfaces of the API. The adapter brings their implementation for ZenBPM as a Spring Boot starter, and a module that runs process tests.

**Nothing is released yet.** Whoever wants to try it builds it from this repository; [the quickstart](docs/quickstart-zenbpm.md) says how.

| Adapter | ZenBPM | Process Engine API | Spring Boot | Java |
|---|---|---|---|---|
| `main` | an unreleased commit, see [Supported engine](#supported-engine) | 1.8 | 4, tried with 4.1.0 | 21 or newer |

## Using it

Import the BOM and add the starter. No other version is needed.

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.pbinitiative.zenbpm</groupId>
      <artifactId>process-engine-adapter-zenbpm-bom</artifactId>
      <version>${zenbpm-adapter.version}</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>org.pbinitiative.zenbpm</groupId>
    <artifactId>process-engine-adapter-zenbpm-spring-boot-starter</artifactId>
  </dependency>
</dependencies>
```

With an engine on `localhost:8080` (REST) and `localhost:9090` (gRPC) this is the whole configuration:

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

The application then injects `StartProcessApi`, `DeploymentApi`, `TaskSubscriptionApi` and the other interfaces.

**Before you move an application from another engine,** read [the deviations](docs/reference-zenbpm.md#deviations). The first three: the result of a task reaches the process only through output mappings, there are no signals, and a message that nothing waits for is lost.

## Documentation

| | |
|---|---|
| [Quickstart](docs/quickstart-zenbpm.md) | a first application, from the engine to a process that has ended |
| [Reference](docs/reference-zenbpm.md) | what each API does on ZenBPM, every property, where ZenBPM differs, and which calls are made to it |
| [Testing](docs/testing-zenbpm.md) | tests of a process and of an application |
| [Example application](examples/README.md) | the one of the Camunda 8 adapter, and what changed when it moved |
| [GAPS.md](GAPS.md) | what the engine does not carry, with the place in its source and the change that would help |
| [DECISIONS.md](DECISIONS.md) | why the adapter does what it does |
| [docs/README.md](docs/README.md) | the analysis, the architecture and the plan |

The adapter is written in Kotlin and modelled on [process-engine-adapters-camunda-8](https://github.com/bpm-crafters/process-engine-adapters-camunda-8). Its sibling [zenbpm-vanillabp-adapter](https://github.com/pbinitiative/zenbpm-vanillabp-adapter) brings [VanillaBP](https://www.vanillabp.io) to the same engine.

## Building

```bash
bin/build-engine-image.sh   # once per engine pin, takes some minutes
./mvnw clean verify
```

The tests start the engine in a container, so Docker has to run. The build needs JDK 21 or newer and refuses an older one;
CI builds on 21. The tests of the scripts also need bash, git, jq, Python 3, GnuPG, zip, unzip and the GNU versions of coreutils, `find` and `sed`, which macOS does not have. [AGENTS.md](AGENTS.md) describes the modules, the conventions and how to run a single test.

[docs/releasing.md](docs/releasing.md) says how a version is named and released, what the snapshots of `main` are, and what is missing for the first release.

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
   `examples/java-zenbpm/docker-compose.yaml` and in the `docker run` of [the quickstart](docs/quickstart-zenbpm.md#start-the-engine).
5. Run `bin/check-engine-copies.sh`, which compares the copies with the engine's files on GitHub. Read what changed in them.
6. Run `./mvnw clean verify`. It fails where the engine reports another commit, or where a copy, this section, the compose file or
   the quickstart still names the old one.

When a release of the engine is pinned, its published image goes into `zenbpm.image` by digest, and
`bin/build-engine-image.sh` is no longer needed, nor is the action `.github/actions/engine-image`. For the example, take `pull_policy: never` out of the compose file then, and the first command out of
[its README](examples/README.md#running-it).

## Licence

Apache License, Version 2.0, see [LICENSE](LICENSE). [NOTICE](NOTICE) names the projects parts of the code are ported from.
