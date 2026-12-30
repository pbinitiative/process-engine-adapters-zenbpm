# Process Engine Adapter ZenBPM

An implementation of the [bpm-crafters Process Engine API](https://github.com/bpm-crafters/process-engine-api)
for the [ZenBPM](https://github.com/pbinitiative/zenbpm) process engine.

**Status: under construction, nothing is released.** The build, the conventions, the tests' engine and the client that
talks to ZenBPM are there, and of the Process Engine API the deployment of BPMN models, the start of a process by definition,
at an element and by message, the correlation of messages, service tasks (subscribing to them, completing them, failing them,
and ending them with a BPMN error) and user tasks (subscribing to them, completing them, ending them with a BPMN error, and
changing their assignee and payload). What is built when stands in the [roadmap](docs/plan/00-roadmap.md), the analysis and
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
4. Name the new commit and image in those comment lines and in the table above.
5. Run `bin/check-engine-copies.sh`, which compares the copies with the engine's files on GitHub. Read what changed in them.
6. Run `./mvnw clean verify`. It fails where the engine reports another commit, or where a copy or this section still names the
   old one.

When a release of the engine is pinned, its published image goes into `zenbpm.image` by digest, and
`bin/build-engine-image.sh` is no longer needed.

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
