# Epic 10: Examples

**Goal.** The example application of the Camunda 8 adapter, running on ZenBPM with the same application code.

**Done when.** A reader clones the repository, starts the compose file and the application, sends the HTTP
requests of the example, and sees a process run to its end.

**Contract references.** D3, D30. Every deviation the example runs into is added to the reference page.

**Model to follow.** `process-engine-adapters-camunda-8/examples/`.

## F10.1 Example application

### S10.1.1 Port the example

- [x] **Depends on:** S7.2.1; the scenario tests also need S8.1.2.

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

**Note from E08, 2026-12-30.** For the scenario tests take `process-engine-adapter-zenbpm-testing` and `process-engine-api-testing-jgiven` with the scope `test`, and `@UseProcessTestInitializer(qualifier = "zenbpm")`; the settings are in [testing-zenbpm.md](../testing-zenbpm.md). What those of the Camunda 8 example do was tried in
`ZenBpmProcessScenarioIT`: retries down to an incident, a boundary timer after 61 seconds, an error at a user task, a task's payload read back. A payload the test completes a task with is in the process only if the model maps it (D13). A scenario must not wait for an instance that a timer or a correlated message started: the test does not
know it, and it stays on the engine. Spring Boot 4.1.0 manages the Testcontainers the module brings, 2.0.5, but JUnit 6.0.3, while `process-engine-api-testing-jgiven` is built with 6.1.3. The JGiven test and three contract suites of this repository pass with 6.0.3 as well (tried on 2026-12-30). A test context is an application instance of its own beside the Spring application, on an engine of its own; to test the
application itself, give the test the addresses of the engine the application uses. A handler of such a test takes the tasks of the application too, so let it subscribe to nothing the application handles.

**Decided by the Implementor, 2026-12-31.**

- *The example's handlers would have hung here, so the core changed.* `AbstractSynchronousTaskHandler` does its work inside the payload supplier of `completeTask`, does not look at the future, and catches what the work throws to send a BPMN error. The adapter asked the supplier on the thread of the command, so the exception ended in the future: with `intValue=42`
  the task stayed open and locked, without a line in the log. Seen on the engine by a test that was red (`ServiceTaskFailureIT`, "a handler that works in the payload supplier can end the task by what that throws"). Options: change the copied handler only; ask the supplier on the caller's thread, as the Camunda 8 adapter does. Built the second, for the completion and the error of
  service tasks and user tasks, since an application that works on Camunda 8 must not hang silently here (decision 51, which supersedes a sentence each in 13 and 41). The map the supplier returns is copied.
- *The handlers wait for the futures as well*, which the original does not: a completion the engine refuses is told by the future alone. Listed as a difference.
- *Packages* are `org.pbinitiative.zenbpm.example.common` and `org.pbinitiative.zenbpm.example.javazenbpm`, not those of the original (decision 2). The README has a `diff` that hides that.
- *The signal's names.* What was `signal` is called the second message everywhere: port, use case, controller, request, constant, element. It needs a correlation key, so the signatures have one more parameter.
- *Two JARs.* The runnable jar has the classifier `exec`. The plain jar stays the module's artifact, since the check of the licence in the jars and Failsafe need it.
- *Lombok* stays, in the examples only, and is named as an annotation processor, without which a JDK from 23 on does not run it.
- *springdoc 3.1.0* in the place of 3.0.1, because it is the release built with Spring Boot 4.1.0.
- *The defects of the original that work all the same*, a thread pool for each request among them, are left.

**Evidence, 2026-12-31.** `SimpleProcessIT` (6 scenarios, the one for the error at the user task included), `JavaZenBpmExampleApplicationIT` (5: the happy path, the error for 42, the error at the user task, an exception that spends three attempts, the requests in the OpenAPI page), `AbstractSynchronousTaskHandlerTest` (1).
In the core: `ServiceTaskFailureIT` (1 new), `ZenBpmServiceTaskCompletionApiImplTest` and `ZenBpmUserTaskCompletionApiImplTest` (2 new each).
Mutants, 7, each seen to fail: the supplier asked on the thread of the command, for service tasks (core and example) and for user tasks; the command begun before the supplier is asked; the map not copied, for either; the handler that does not wait for its completion; the model without an output mapping. Two of the seven are the code as it was before.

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
