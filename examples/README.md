# Example application

`java-zenbpm` is a Spring Boot application with a process on ZenBPM. It is the example application of the
[Camunda 8 adapter](https://github.com/bpm-crafters/process-engine-adapters-camunda-8/tree/d107524c401e913154769224ade002a31b709277/examples), ported to show what changes when an application moves from one
engine to the other, and what does not.

| Module | What it holds |
|---|---|
| `java-common-fixture` | the application: REST requests, use cases, the handlers of the tasks. It uses the Process Engine API and names no engine. |
| `java-zenbpm` | the starter of the adapter, the configuration, the process model and the tests |

None of it is published.

## The process

`simple-process.bpmn`:

1. A service task, done by `ExecuteActionTaskHandler`. When `intValue` is a multiple of 42 it ends the task with a BPMN error.
2. A user task, assigned to `kermit`. A person completes it or ends it with an error, or it is left after a minute.
3. A send task, done by `SendingTaskHandler`.
4. The process waits for the message `message1` and ends.

After an error or the minute, the process waits for the message `message2` and ends abnormally. Both messages are correlated by the variable `stringValue`.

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

### In the tests

`SimpleProcessIT` has the scenarios of the Camunda 8 example. Only the qualifier names the engine. The scenario in which the user task ends with an error is disabled there and runs here.
`JavaZenBpmExampleApplicationIT` drives the application itself, with its own handlers, through its HTTP requests.
