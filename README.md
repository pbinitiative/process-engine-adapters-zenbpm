# Process Engine Adapter ZenBPM

An implementation of the [bpm-crafters Process Engine API](https://github.com/bpm-crafters/process-engine-api)
for the [ZenBPM](https://github.com/pbinitiative/zenbpm) process engine.

**Status: under construction, nothing is released.** The build, the conventions and the tests' engine are being laid;
the adapter itself does nothing yet. What is built when stands in the [roadmap](docs/plan/00-roadmap.md), the analysis
and the architecture in [docs/README.md](docs/README.md), and why things are as they are in [DECISIONS.md](DECISIONS.md).

| | |
|---|---|
| Home | `github.com/pbinitiative/process-engine-adapters-zenbpm` |
| Process Engine API | 1.8 |
| ZenBPM | branch `feature/process-engine-api-enablement`, commit `a1c174fe`; a release that contains it is needed before the adapter is released |
| Language | Kotlin |
| Java | 17 for the client and the core; 21 for the Spring Boot starter, the testing module and the examples |
| Runtime | Spring Boot first; Quarkus later |
| Modelled on | [process-engine-adapters-camunda-8](https://github.com/bpm-crafters/process-engine-adapters-camunda-8) |
| Sibling | [zenbpm-vanillabp-adapter](https://github.com/pbinitiative/zenbpm-vanillabp-adapter) |

## Building

```bash
./mvnw clean verify
```

Use JDK 21 or newer. JDK 17 works too and leaves out the modules that need Java 21. [AGENTS.md](AGENTS.md) describes the
modules, the conventions and how to run a single test.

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
