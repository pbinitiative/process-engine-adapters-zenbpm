# Example application

`java-zenbpm` is a Spring Boot application with a process on ZenBPM. It is the example application of the
[Camunda 8 adapter](https://github.com/bpm-crafters/process-engine-adapters-camunda-8/tree/d107524c401e913154769224ade002a31b709277/examples), ported to show what changes when an application moves from one
engine to the other, and what does not.

| Module | What it holds |
|---|---|
| `java-common-fixture` | the application: REST requests, use cases, the handlers of the tasks. It uses the Process Engine API and names no engine. |
| `java-zenbpm` | the starter of the adapter, the configuration, the process models, a worker with an annotation, and the tests |

None of it is published. Whoever begins with the adapter finds a smaller application in [the quickstart](../docs/quickstart-zenbpm.md); its project is in `quickstart`.

## Running it

It needs JDK 21 or newer, git, make and Docker with compose. Nothing is published yet, neither the adapter nor the image of the engine, so both are built from this repository. From its root:

```bash
bin/build-engine-image.sh                                             # once, takes some minutes
./mvnw package -DskipTests
docker compose -f examples/java-zenbpm/docker-compose.yaml up -d --wait
java -jar examples/java-zenbpm/target/*-exec.jar
```

Then send the requests of [simple-process-demo.http](java-zenbpm/simple-process-demo.http), from top to bottom. They deploy the process, start it, complete its user task, correlate the message, and ask the engine whether the instance has ended. Then they start one whose first task ends with an error, and a greeting. An IDE of
JetBrains runs the file with a click. Without one, on Linux:

```bash
docker run --rm --network host --volume "$PWD/examples/java-zenbpm:/workdir:ro" jetbrains/intellij-http-client:2026.3.2 --no-progress simple-process-demo.http
```

It prints each request and ends with `RUN SUCCESSFUL`. Single requests can be sent from `http://localhost:18082/swagger-ui/index.html`.

**In the user interface of ZenBPM.** `docker compose -f examples/java-zenbpm/docker-compose.yaml --profile ui up -d --wait` starts it on `http://localhost:8081`. It is made for ZenBPM v1.11.0 and not for the pinned commit; the pages named here work with the pinned one as well. Under *Processes*, *Instances* choose an instance. The diagram
shows where it waits. *Jobs* has its tasks with their retries and what went in and out, *Variables* what the output mappings brought into the process.

**The end.** Stop the application with Ctrl+C, and the engine with `docker compose -f examples/java-zenbpm/docker-compose.yaml --profile ui down`. The engine has no volume, so it forgets everything then.

**Other ports.** Set `EXAMPLE_PORT` (18082), `ZENBPM_REST_PORT` (8080), `ZENBPM_GRPC_PORT` (9090) and `ZENBPM_UI_PORT` (8081) for the compose file and the application alike, and change the first two lines with an address in the request file.

**When the engine does not start.** Now and then a new one gives up with `failed to bootstrap cluster: boot timeout`. Start it again.

`bin/run-example.sh` does all of this without a person, behind the first two commands, and stops what it started. CI runs it.

## The simple process

`simple-process.bpmn`:

1. A service task, done by `ExecuteActionTaskHandler`. When `intValue` is a multiple of 42 it ends the task with a BPMN error.
2. A user task, assigned to `kermit`. A person completes it or ends it with an error, or it is left after a minute.
3. A send task, done by `SendingTaskHandler`.
4. The process waits for the message `message1` and ends.

After an error or the minute, the process waits for the message `message2` and ends abnormally. Both messages are correlated by the variable `stringValue`, which is the `value` of the request that starts the process.
**Give each instance a `value` of its own.** ZenBPM lets one instance only wait for a message with the same key. A second one is started and answered `201` as well, and fails with an incident when it reaches the message ([gap 28](../GAPS.md)).

## The worker with an annotation

`GreetingWorker` does a task without a subscription and without a completion of its own. [process-engine-worker](https://github.com/bpm-crafters/process-engine-worker) does both for a method with `@ProcessEngineWorker`. The Camunda 8 example has nothing like it, so it has a process
of its own, `greeting.bpmn`, and the simple process stays comparable. `POST /greetings?name=Kermit` starts it.

```java
@ProcessEngineWorker("greet")
public Map<String, Object> greet(@Variable("name") String name) throws BpmnErrorOccurred {
```

What to know when a worker runs on ZenBPM:

- **The task needs an output mapping for each value the worker returns.** The returned map is the payload of the completion, and without a mapping the process does not get it ([gap 4](../GAPS.md)). `greeting.bpmn` has one, `=greeting`.
- **`BpmnErrorOccurred`** ends the task with a BPMN error. Its variables arrive without a mapping. Any other exception fails the task and spends one of the `retries` of the model.
- **The application adds `spring-tx`.** Version 0.9.0 of the library needs its classes and does not bring them. Without them the application does not start (`NoClassDefFoundError: org/springframework/transaction/TransactionStatus`). A transaction manager is needed only by a worker with `@Transactional`.
- **The class of the worker is public**, not only the method. Otherwise each call fails with an `IllegalAccessException`, and the process ends in an incident.
- **The library deploys** the models of `bpmn-resource-pattern` when the application starts, if `dev.bpm-crafters.process-api.worker.deployment.enabled` is `true`.
- **At the start it writes some warnings** of `CglibAopProxy` and `BeanPostProcessorChecker`. They do no harm here.

## What differs from the Camunda 8 example

### In `java-common-fixture`

- **A second message in the place of the signal.** ZenBPM has no signals ([gap 1](../GAPS.md)). So `SignalInPort`, `SignalUseCase` and the request `/signal` are `CorrelateSecondMessageInPort`, `CorrelateSecondMessageUseCase` and `/correlate-second/{correlationKey}` here. A message needs a correlation key, which a signal does not.
- **The handlers wait for their commands.** `AbstractSynchronousTaskHandler` calls `join()` on the three futures. When the engine refuses a completion, only the future tells, and the task is then failed instead of staying open.
- **Two comments** about Camunda 8 are changed or gone.
- **The form of the files:** the package, the licence header, and no wildcard imports.

This shows it, from the root of this repository:

```bash
git clone https://github.com/bpm-crafters/process-engine-adapters-camunda-8 ../camunda-8
git -C ../camunda-8 checkout d107524c401e913154769224ade002a31b709277
diff -rB -I '^import ' -I '^package ' -I '^/\*$' -I '^ \*' \
  ../camunda-8/examples/java-common-fixture/src/main/java/dev/bpmcrafters/example/common \
  examples/java-common-fixture/src/main/java/org/pbinitiative/zenbpm/example/common
```

### In the process model

- **Output mappings** on the service task, the user task and the send task. Without them a task completes and its result does not reach the process ([gap 4](../GAPS.md)). The variables of a BPMN error and of a message arrive without a mapping.
- **`retries="3"`** on the service task and the send task. Without it a task has one attempt ([gap 14](../GAPS.md)).
- **No candidate users and groups.** The user task has its assignee only ([gap 10](../GAPS.md)).
- **No form and no `userTask` element.** A user task without a type of its own is found by the adapter as it is.
- **A message catch event** for the signal, and the namespace of the extension elements is that of ZenBPM.

### In the request file and the configuration

- **`simple-process-demo.http`** deploys the process itself and makes its keys without a request to another server. It waits longer for the user task, runs a second process to its other end, starts the greeting, and asks the engine whether each has ended. The original stops behind the message. `wait.js` is not needed.
- **`application.yml`** has the properties of this adapter, takes its ports from variables, has the settings of the worker library, and other loggers. The profiles for the other ways to run Camunda 8 are gone.

### In the tests

`SimpleProcessIT` has the scenarios of the Camunda 8 example. Only the qualifier names the engine. The scenario in which the user task ends with an error is disabled there and runs here.
`JavaZenBpmExampleApplicationIT` drives the application itself, with its own handlers, through its HTTP requests, and `GreetingWorkerIT` does so for the worker with an annotation. Neither is in the original.
