# Epic 10: Examples

**Goal.** The example application of the Camunda 8 adapter, running on ZenBPM with the same application code.

**Done when.** A reader clones the repository, starts the compose file and the application, sends the HTTP
requests of the example, and sees a process run to its end.

**Contract references.** D3, D30. Every deviation the example runs into is added to the reference page.

**Model to follow.** `process-engine-adapters-camunda-8/examples/`.

## F10.1 Example application

### S10.1.1 Port the example

- [ ] **Depends on:** S7.2.1; the scenario tests also need S8.1.2.

**Instructions**

1. Copy `java-common-fixture`: its ports, handlers and lifecycle bindings use only the API. Its signal step cannot run here (G1): `WorkflowAdapter` sends a signal, and `SimpleProcessTest` tests it. Replace the signal by a second message in the model, the adapter class, the test and the request file.
2. Create `java-zenbpm` from `java-c8`: the starter dependency, `application.yml` with the adapter's properties, and the process model with `zenbpm:` extension elements.
3. Where the Camunda 8 model uses something ZenBPM lacks (the signal, candidate groups), change the model and list the change in the example's README. Declare output mappings on every task whose result the process uses (D13), and list that as well.
4. Port the JGiven scenario tests on `zenbpm-testing`.

**Tests**

- The scenario tests pass against the engine container.
- The diff between the two `java-common-fixture` copies is explained in the README: the signal step, and nothing else that is not listed.

**Note from E07, 2026-12-30.** The smallest `application.yml` stands in the README. The application waits for its engine for a minute, so a compose file may start both at once, and it deploys at `INFRASTRUCTURE_READY` or later (decision 48). Without a web server it stays alive while tasks are delivered to it. The names of the
API beans are those of the Camunda 8 starter with `zenbpm-` for `c8-`, except `zenbpm-task-subscription-api` (decision 47).

### S10.1.2 Compose file and requests

- [ ] **Depends on:** S10.1.1.

**Instructions**

1. A `docker-compose.yaml` with one ZenBPM node at the pinned image, and optionally the ZenBPM UI.
2. The `.http` request file of the Camunda 8 example, with the signal request replaced as in S10.1.1.
3. A README: start, run, what to look at in the UI.

**Tests**

- CI starts the compose file, starts the application, runs the requests with an HTTP client and checks that the instance is finished.

### S10.1.3 `process-engine-worker`

- [ ] **Depends on:** S10.1.1.

**Instructions**

1. Add a second handler to the example that uses the `@ProcessEngineWorker` annotation of `process-engine-worker` instead of a manual subscription.
2. Record what the worker library expects of an adapter beyond the API, if anything. A worker's return value is its completion payload, so the task of this handler needs output mappings for what it returns (D13); say so in the README.

**Tests**

- The annotated worker receives and completes a task, with its result as a process variable.
- A worker that throws a `BpmnErrorOccurred` ends the task with a BPMN error.
- Twice as many waiting tasks as handler threads all complete. The worker waits for its own completion inside the handler (D39).

**Note from E07, 2026-12-30.** `process-engine-worker` 0.9.1-SNAPSHOT is built with Spring Boot 3.5.16, and the starter with 4.1.0. Whether its auto-configuration works on Spring Boot 4 was not tried: try it before anything else of this story.
