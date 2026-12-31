# Epic 10: Examples

**Goal.** The example application of the Camunda 8 adapter, running on ZenBPM with the same application code.

**Done when.** A reader clones the repository, starts the compose file and the application, sends the HTTP
requests of the example, and sees a process run to its end.

*Met, 2026-12-31.* Done once by hand from a fresh clone of the branch, with the commands of [the README](../../examples/README.md) as they stand there and on the default ports: image script (the image was there already), `package`, compose file, application, request file. All 11 requests were answered as expected. The engine
showed three instances as `completed`: the simple process with what the tasks, the person and the message brought, the one that had an error, and the greeting. After Ctrl+C and `down` nothing was left running. CI does the same for every pull request, in the step "Run the example as its README says" of the job `build`. This is
also the demo of milestone M4. Not tried: another system than Linux, and the image of the engine built anew from this clone, which every run of CI without a cached image does.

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

- [x] **Depends on:** S10.1.1.

**Instructions**

1. A `docker-compose.yaml` with one ZenBPM node at the pinned image, and optionally the ZenBPM UI.
2. The `.http` request file of the Camunda 8 example, with the signal request replaced as in S10.1.1.
3. A README: start, run, what to look at in the UI.

**Tests**

- CI starts the compose file, starts the application, runs the requests with an HTTP client and checks that the instance is finished.

**Decided by the Implementor, 2026-12-31.**

- *The test in CI is a script*, `bin/run-example.sh`, that a person can run as well. It is a step of the job `build` behind the Maven build and uses its jar: only `build` is required, so a job of its own could be red without holding a merge.
- *Pauses, and no polling.* The HTTP client of JetBrains cannot repeat a request until its answer fits (its documentation has nothing for it, read on 2026-12-31). So the file waits 15 seconds for the user task, which is looked for every five, and five before each message, which ZenBPM drops when nothing waits yet (gap 6).
- *A second run in the request file*, with `intValue=42`, shows the BPMN error and the second message, which nothing else in the file would.
- *The keys are made in the first request.* The client runs the script in front of a request once more for the line it prints, so a request that made a key and used it would be printed with another key than it was sent with (tried).
- *The ports of the request file* are two lines at its top, and the script changes them in a copy: a variable in the file wins over one given with `-V` (tried).
- *When the application is ready* is read from the log line of the lifecycle's phase `RUNNING`. Spring's own "Started" comes before the wait for the engine; with that one a wrong engine address was reported as a failed request.
- *The compose file binds to `127.0.0.1`*, because the engine has no login, and never pulls the engine's image, which no registry has. It has no volume.
- *The user interface* is that of v1.11.0, behind the profile `ui`. It was opened on the pinned engine: the lists of processes and of instances, and the page of an instance with its diagram, *Jobs* and *Variables*, show what the README says.

**Evidence, 2026-12-31.** `bin/run-example.sh` ends with 0 after nine requests and in about 80 seconds, on ports of its own. It was seen to end with 1, print the logs and leave nothing behind: with a wrong value expected in the request file, with an application that does not find its engine, with a port that is taken; and with 143 when it was terminated.
`EnginePinConventionTest` holds the compose file to the pin ("a compose file that still starts another image is a violation"; with another image in the compose file five of its tests fail). `actionlint` and `shellcheck` are clean. The full build: 1075 unit tests and 420 engine tests, one of them skipped (signals).

### S10.1.3 `process-engine-worker`

- [x] **Depends on:** S10.1.1.

**Instructions**

1. Add a second handler to the example that uses the `@ProcessEngineWorker` annotation of `process-engine-worker` instead of a manual subscription.
2. Record what the worker library expects of an adapter beyond the API, if anything. A worker's return value is its completion payload, so the task of this handler needs output mappings for what it returns (D13); say so in the README.

**Tests**

- The annotated worker receives and completes a task, with its result as a process variable.
- A worker that throws a `BpmnErrorOccurred` ends the task with a BPMN error.
- Twice as many waiting tasks as handler threads all complete. The worker waits for its own completion inside the handler (D39).

**Note from E07, 2026-12-30.** `process-engine-worker` 0.9.1-SNAPSHOT is built with Spring Boot 3.5.16, and the starter with 4.1.0. Whether its auto-configuration works on Spring Boot 4 was not tried: try it before anything else of this story.

**Decided by the Implementor, 2026-12-31.**

- *A process of its own*, `greeting.bpmn`, started by `POST /greetings`, and not another handler in the simple process: a third service task there would have to be explained as a difference in the model and in the scenarios.
- *Version 0.9.0*, the last release. A snapshot would tie the build to something that changes. It runs on Spring Boot 4.1.0 with one addition, `spring-tx`.
- *The library deploys the process* at the start, which shows the other way beside the deployment by a request.
- *The third test has a worker of its own*, which waits until every handler thread is in it. With the worker of the example the threads could free themselves in time, and the test would pass without the thing it is there for.

**What the worker library expects of an adapter beyond the API.** Nothing the adapter does not have. No issue was opened there.

| What | How it is known |
|---|---|
| The lifecycle bridge has to drive `SUBSCRIPTION_REGISTRATION`, where the workers subscribe, and `SUBSCRIPTIONS_REGISTERED`, where the library deploys | seen in the log of `GreetingWorkerIT` |
| Commands must not run on the threads of the handlers, for the worker waits in the handler for a completion, an error and a failure (decision 39) | `GreetingWorkerIT`, and the mutant below |
| `retries` in the meta of a task: the library fails it with one less, and with no number when the entry is missing | read in 0.9.0; the task of a worker that throws had three attempts and then an incident |
| The names of the `@Variable` parameters come as `payloadDescription`, the lock duration and the tenant of the annotation as restrictions | the first seen in the log, the others read. All three are supported |
| A Jackson mapper as a bean, for the parameters. `spring-boot-starter-webmvc` brings one | read |
| `spring-tx`, which its POM does not name for users. Without it the application ends with `NoClassDefFoundError: org/springframework/transaction/TransactionStatus`. No transaction manager is needed unless a worker is `@Transactional` | tried; the last half sentence is read |
| A public class for the worker. Otherwise `IllegalAccessException` at each call, and an incident | tried |

**Evidence, 2026-12-31.** `GreetingWorkerIT` (3: what the worker returns is a process variable; `BpmnErrorOccurred` takes the path of the boundary event; four tasks on two handler threads, each worker waiting for the other thread, all complete). `bin/run-example.sh` sends two more requests, 11 in all, and finds the greeting on the instance.
Mutants, 2, each seen to fail: the model without its output mapping; the commands on the pool of the handlers, where the third test alone hangs until its deadline. The full build: 1075 unit tests and 423 engine tests, one of them skipped (signals).

**Answers to the reviews of E10, 2026-12-31.** Three complete reports (Claude Fable 5.2, Claude Opus 5.6, GPT-6.2 Sol), no Blocker, nine distinct findings, all valid. Each was checked in the source, by a probe or by a test that failed first.

- *A BPMN error whose supplier outlasted its delivery was sent in the name of the next one.* Decision 51 lets the command begin after the supplier, and the delivery was looked up only there. When the job had come again by then, the error of the first attempt ended the second. The delivery is taken when the call is made now, so the engine refuses the old token: `ZenBpmServiceTaskCompletionApiImplTest` ("an error whose supplier outlasts the delivery is sent in the name of that one, and leaves the next one alone"), `ServiceTaskFailureIT` ("an error whose work outlasts the delivery does not end the next one"), both red before the change. Decision 51 says so. A user task has no token, and nothing changes there.
- *The pin check read the whole compose file*, so the pin in a comment was enough. It reads the image of the service `zenbpm` and compares all of it: `EnginePinConventionTest` ("a compose file that names the pin anywhere but at the engine is a violation").
- *A signal to `bin/run-example.sh` alone waited for the HTTP client*, because bash runs a trap only when the command in front has ended. Long commands run in the background and are waited for, and the client's container is removed by its name.
- *Two of the three `join()` calls of the copied handler were held by no test.* `AbstractSynchronousTaskHandlerTest` has one for a refused error and one for a refused failure.
- *A second instance with the same `value` fails* (gap 28), and nothing told a reader of the example. The example's README says it, and the reference page has a note.
- *The sentence on workers that throw had no test:* `GreetingWorkerIT` ("spendsTheRetriesOfATaskThatCannotBeDone").
- *Documents:* "Moving the pin" to a published image names `pull_policy: never`, which has to go then. The example's README lists the differences of the request file and of the configuration. The three ported files that are not Java name their origin.

**Build** with the fixes, on four cores: `./mvnw clean verify` green, 1079 unit tests and 425 engine tests, of which one is skipped, the scenario about signals. `bin/run-example.sh` on its jar ends with 0, all 11 requests answered as expected. With a `TERM` to the script alone while the HTTP client ran it ended with 143 after a second and left no container, network or process behind. Mutants, both killed: the two `join()` calls removed, and the old check of the pin.
