---
title: ZenBPM Reference
---

What the adapter does with the Process Engine API on [ZenBPM](https://github.com/pbinitiative/zenbpm). Whoever begins with it finds a first application in the [quickstart](quickstart-zenbpm.md), and process tests on [the testing page](testing-zenbpm.md).

A name such as `DeploymentApiIT` is the test that holds what is said before it. The tests stand in [engine-adapter][tests] and in the examples beside it. A number such as [gap 4][gaps] names a row of the list of what the engine does not carry, with the place in its source and the engine change that would close the gap.

# Delivery modes and their impact

The adapter delivers service tasks and user tasks through independent strategies. Service tasks are pushed by the engine, and user tasks are looked for.

## Process application lifecycle

The Spring Boot starter follows the lifecycle of the Process Engine API.

| Phase | What the adapter does |
|---|---|
| right before `INFRASTRUCTURE_READY` | It waits until the engine is ready, for `engine.startup-wait` at most. Then the start of the application fails and says what to look at. An application that deploys its processes at `INFRASTRUCTURE_READY` finds the engine there (`StartupCheckIT`, `ZenBpmEngineWaitTest`). |
| `SUBSCRIPTION_REGISTRATION` | It takes subscriptions, as it does before and after that. No task is delivered yet (`DeliveryLifecycleIT`). |
| `RUNNING` | It delivers service tasks, and looks for user tasks at once (`DeliveryLifecycleIT`, `ScheduledUserTaskDeliveryTest`). |
| `STOPPING` | It delivers nothing more, waits for the handlers and commands that still run, for `service-tasks.shutdown-grace` at most, and closes the stream last. A task that is open then goes to another instance of the application at once (`DeliveryStopIT`, `ServiceTaskDeliveryIT`). |

- **Another engine than the tested one** is a warning at the start, with both commits, and no failure (`ZenBpmEngineWaitTest`).
- **During the wait** a web server answers already (`WaitForTheEngineTest`), and the availability states `liveness` and `readiness` of Spring Boot are down (`StartupCheckIT`). In Kubernetes give the pod a startup probe that allows for more than `engine.startup-wait`, or a liveness probe restarts it before the wait is over.
- **The end can take longer than the grace,** by up to seven seconds for the commands that are under way (`ZenBpmEngineConnectionTest`) and the connection. With a web server the time of its graceful end comes on top, `spring.lifecycle.timeout-per-shutdown-phase`. Keep the sum below the time after which the application is killed, 30 seconds in Kubernetes.
- **Without a web server** the application stays alive for as long as the adapter delivers tasks to it. With `CUSTOM` for service tasks, and `CUSTOM` or `DISABLED` for user tasks, it ends when it is done. If it has to stay, set `spring.main.keep-alive=true` (`KeepAliveIT`).
- **Health.** With Spring Boot's actuator there is a health contributor `zenbpm`. It is down while the engine says that it is not ready, or says nothing. A broken job stream is a detail and does not make it down (`ZenBpmHealthIndicatorTest`, `ZenBpmHealthIT`). Add it to the group `readiness` if the application should get no requests without its engine, and leave it out of `liveness`: a restart of the application brings no engine back.
- **Beans.** Every bean of the adapter gives way to one of the same type (`ZenBpmAutoConfigurationTest`), and the health contributor to one with its name, `zenbpmHealthIndicator` (`ZenBpmHealthIndicatorTest`). Beans of the type `TaskExecutionObserver` are told of deliveries, completions and ends. One that wants to complete tasks itself asks for the API later, with an `ObjectProvider` or `@Lazy` (`TaskObserversIT`, `ZenBpmAutoConfigurationTest`).

## Service Tasks

| Strategy | Implementation | Impact |
|---|---|---|
| `SUBSCRIPTION` | One job stream (gRPC) for each application instance. The `taskDescriptionKey` of a subscription is the job type. | The engine pushes the jobs. The adapter keeps each one locked until the application ends the task, for `service-tasks.max-lock-time` at most (`ServiceTaskLockIT`). A subscription that asks for a longer lock than that gets it (`JobLockKeeperTest`). |
| `CUSTOM` | No stream and no delivery. | The application delivers itself. The API to complete service tasks is there all the same (`ZenBpmAutoConfigurationTest`). |

- **A handler may return before the task ends.** The lock is extended when half of it is over (`JobLockKeeperTest`), and the open task does not take the place of a running one (`ServiceTaskLockIT`). After `service-tasks.max-lock-time` the task is given up: its termination handler is called with `delete`, and the engine delivers it again (`ServiceTaskLockIT`).
- **A task may be delivered twice**, so a handler has to be safe to repeat. When the stream breaks and the task comes back to the instance that still has it, the handler is not called again (`ServiceTaskRepeatIT`).
- **A handler that throws fails its task** and spends one of its retries. The next attempt comes after the `retryBackoff` of the model, or after `service-tasks.retry-timeout-in-seconds` where that is set (`ServiceTaskDeliveryIT`).
- **`failTask`** sends the retries and the pause of the command. Without retries the engine counts. Without a pause it is that of `service-tasks.retry-timeout-in-seconds`, and where that is not set the `retryBackoff` of the model (`ZenBpmServiceTaskCompletionApiImplTest`). A `retryCount` of 0 is an incident at once (`ServiceTaskFailureIT`).
- **A task that ends** is told to the termination handler of its subscription once (`OpenDeliveryTest`). The reason is `complete` for everything the application asked for, a failure and a BPMN error included, and also when somebody else completed the task (`JobLockKeeperTest`). It is `delete` for the rest (`ZenBpmServiceTaskCompletionApiImplTest`, `ServiceTaskFailureIT`).
- **For a method with `@ProcessEngineWorker`** of [process-engine-worker](https://github.com/bpm-crafters/process-engine-worker) a few things have to be right: `spring-tx` on the class path, a public class, and an output mapping for each value the method returns (`GreetingWorkerIT`). What happens without the first two was seen in trials, and no test holds it. [The example][worker] has the whole list.

### Ending a task

This holds for service tasks and for user tasks.

- **The supplier of the payload is asked before the call returns, on the thread of the caller,** and what it throws is thrown by the call. Nothing was sent then, and the task can still be ended in another way (`ZenBpmServiceTaskCompletionApiImplTest`, `ZenBpmUserTaskCompletionApiImplTest`).
- **What goes wrong later fails the future only:** a value that cannot be written as JSON, and a refusal of the engine (`ServiceTaskCompletionIT`, `UserTaskCompletionIT`). A handler that does not look at the future does not learn of it. In a handler `join()` is enough; many handlers may wait like that at the same time (`ServiceTaskLockIT`).
- **A completion may be repeated.** The engine accepts a second one for a task that is completed, and the process goes on once (`ServiceTaskCompletionIT`, `UserTaskCompletionIT`).
- **`completeTaskByError`** goes to the event that catches the code. When nothing catches it, the engine has accepted it all the same, the future succeeds and the process has an incident (`ServiceTaskFailureIT`, `UserTaskCompletionIT`).

## User Tasks

| Strategy | Implementation | Impact |
|---|---|---|
| `SCHEDULED` | Lists the active jobs of the types in `user-tasks.job-types`, `user-tasks.schedule-delivery-fixed-rate-in-seconds` after the end of the last look. | A new task, a new assignee and the end of a task are seen at the next look (`UserTaskDeliveryIT`, `UserTaskTerminationIT`). The handlers run one after another, on the thread that looks (`PullUserTaskDeliveryTest`). |
| `CUSTOM` | No look and no delivery. | The application delivers itself. Subscriptions are accepted, and tasks can be completed and changed (`ZenBpmAutoConfigurationTest`, `ZenBpmUserTaskCompletionApiImplTest`). |
| `DISABLED` | Nothing looks. | For an application without user tasks. A subscription for user tasks is refused with an `UnsupportedOperationException` (`ZenBpmTaskSubscriptionApiImplTest`). |

- **The reasons** of a delivery are `create`, `assign` for another assignee, and `update` for a payload this application instance changed. A payload that was changed elsewhere is not told (`UserTaskDeliveryIT`, `UserTaskModificationIT`).
- **A handler that throws** gets its task again, at the next look at first and then after longer pauses (`UserTaskDeliveryIT`, `PullUserTaskDeliveryTest`).
- **A user task with a job type of its own** in the model is delivered only when `user-tasks.job-types` has that type (`UserTaskDeliveryIT`).
- **Only a user task can be ended or changed here.** The adapter refuses the id of a service task, and changes no task that has ended (`UserTaskCompletionIT`, `UserTaskModificationIT`).
- **What can be changed** is the assignee, with `AssignTaskCmd` and `UnassignTaskCmd`, and the payload, with `UpdatePayloadTaskCmd` and `DeletePayloadTaskCmd`. A `CompositeModifyTaskCmd` is checked as a whole before anything is sent. When one of its parts fails after that, those before it stay done, and the text of the exception says which (`ZenBpmUserTaskModificationApiImplTest`).

# Deployment and start

**Deployment.** A `DeployBundleCommand` takes resources ending in `.bpmn` and `.dmn` and sends them one by one, in their order. `deploymentKey` has the keys of their definitions, separated by commas (`DeploymentApiImplTest`, `DeploymentApiIT`).

- **Put a DMN file in front of the process that asks its decisions.** An instance that reaches a decision nobody has deployed yet fails (`DeploymentApiIT`).
- **Give each process a file of its own**, well-formed and in UTF-8. The adapter refuses other files before it sends anything, also where the engine would take them (`DeploymentApiImplTest`, [gap 32][gaps]).
- **Give a process a version tag** if several releases of the application deploy it. The same file sent again changes nothing, but an older one becomes the latest version again, unless it has a tag. For a DMN file a tag does not help (`DeploymentApiIT`).
- **Give the `definitions` of each DMN file an id of its own.** The engine takes files with one id for versions of one file (`DeploymentApiIT`).
- **A command can be deployed once,** since its streams are read then. `NamedResource.fromFile` of version 1.8 of the API closes its stream too early, so use `NamedResource.fromClasspath`, or open the file and pass `NamedResource(name, stream)` (`DeploymentApiImplTest`).

**Start.** These commands start an instance:

| Command | What is started | Restrictions |
|---|---|---|
| `StartProcessByDefinitionCmd` | the latest version of the process with this id (`StartProcessApiIT`) | `businessKey` becomes the business key of the instance |
| `StartProcessByDefinitionAtElementCmd` | the same, at an element. For a process the engine does not know it fails after two seconds, since a node of the engine may not have seen a new one yet (`StartProcessApiImplTest`) | `businessKey` is refused |
| `StartProcessByMessageCmd` | the process that begins with the message (`StartProcessApiIT`) | `businessKey` is refused |

`processDefinitionKey` is accepted everywhere and selects nothing, `tenantId` and `withoutTenantId` have no effect, and any other restriction is refused (`StartProcessApiImplTest`). `instanceId` is the key of the instance at the engine (`StartProcessApiIT`).

- **A start by definition may be answered with an instance that has failed already,** when its first step has an incident. The future succeeds, and the log has a warning that names the instance (`StartProcessApiIT`).
- **A start by message during a rolling update can be answered `404`**, as if no process began with the message, while the engine takes in a new version of the process. This was seen in a trial, and no test holds it. The adapter does not repeat the start; the application may do that when it knows that there is no instance.

# Configuration Overview

Spring Boot configuration is rooted at `dev.bpm-crafters.process-api.adapter.zenbpm`. The adapter does nothing until `enabled` is `true`. The smallest configuration, for an engine on the default ports:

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

| Property | Default | Description |
|---|---|---|
| `enabled` | `false` | Switches the adapter on. Without it there is no bean of the adapter. |
| `engine.rest-address` | `http://localhost:8080` | Base address of the REST API, without `/v1`. |
| `engine.grpc-address` | `localhost:9090` | Address of the job stream, as `host:port`. |
| `engine.grpc-plaintext` | `true` | `false` for a proxy that offers TLS. |
| `engine.client-id` | the host name and a random suffix | Names this application instance on the stream. No other instance may have the same. |
| `engine.request-timeout` | `10s` | How long one REST call may take, that of the health contributor included. |
| `engine.command-retry-time` | `30s` | How long a call that is safe to repeat is repeated while the engine cannot be asked. |
| `engine.startup-wait` | `1m` | How long the start waits for the engine. The last question may take `engine.request-timeout` more. `0s` asks once. |
| `engine.headers` | none | Fixed headers for every call, for a proxy that authenticates. |
| `service-tasks.delivery-strategy` | required | `SUBSCRIPTION` or `CUSTOM`. |
| `service-tasks.max-active-jobs` | `32` | How many jobs of one type may run or wait for a thread. Tasks that are open after their handler returned come on top. |
| `service-tasks.handler-threads` | `32` | How many handlers run at once, over all job types. |
| `service-tasks.lock-time-in-seconds` | `300` | How long a job is locked at a time. A subscription can ask for another time with `workerLockDurationInMilliseconds`. It should be several times `engine.request-timeout`. |
| `service-tasks.max-lock-time` | `1h` | How long a task may stay open before it is given up and delivered again. |
| `service-tasks.retry-timeout-in-seconds` | none | Pause after a failure whose command names none. Without it the `retryBackoff` of the model decides. |
| `service-tasks.unmatched-max-backoff` | `1m` | Longest pause of a job that no subscription accepts. |
| `service-tasks.shutdown-grace` | `20s` | How long the stop waits for handlers of both kinds, and for commands about service tasks. |
| `user-tasks.delivery-strategy` | required | `SCHEDULED`, `CUSTOM` or `DISABLED`. |
| `user-tasks.schedule-delivery-fixed-rate-in-seconds` | `5` | Time from the end of one look to the beginning of the next. |
| `user-tasks.job-types` | `user-task-type` | The job types that are user tasks. No subscription for service tasks may name one of them. |
| `correlation.retry-window` | `0s` | How long a message that nothing waits for is published again. Read [the harm that can do](#message-correlation) first. |

A duration is a number with a unit, as in `10s`, or as in `PT10S`. A number without a unit is one of milliseconds, except where the name of the property says seconds (`ZenBpmAdapterPropertiesTest`).

A value that is missing or cannot work stops the start, and the log names its property (`ZenBpmAdapterPropertiesTest`).

- **Environment variables.** Dots become underscores and dashes are left out, as everywhere in Spring Boot. `user-tasks.delivery-strategy` is `DEV_BPMCRAFTERS_PROCESSAPI_ADAPTER_ZENBPM_USERTASKS_DELIVERYSTRATEGY`. The name of a header loses its case and its dashes on this way, so write it into a file and take only its value from a variable, as in `X-Api-Key: ${API_KEY}` (`ZenBpmAdapterPropertiesTest`).
- **A proxy.** The engine itself checks no credentials. Behind a proxy that does, set `engine.headers`, an `https` address, and `engine.grpc-plaintext` to `false` (`ZenBpmRestClientTest`, `ZenBpmJobStreamTest`). The values of the headers appear in no text of the adapter (`ZenBpmAdapterPropertiesTest`, `ZenBpmErrorsTest`). Where a proxy quotes one in its answer, only a value of at least four characters is taken out (`ZenBpmClientConfigurationTest`).

**Variables are written with the Jackson of the application:** the one `JsonMapper` bean of Jackson 3, which Spring Boot 4 brings, else the one `ObjectMapper` bean of Jackson 2 (`ZenBpmAutoConfigurationTest`). They differ, and the adapter does not even that out (`VariablesConvertersTest`):

| | Jackson 3 by itself | Jackson 2 by itself |
|---|---|---|
| a `LocalDate` in a payload | an ISO text | refused, until the mapper has the module for `java.time` |
| an enum with a `toString` of its own | written with `toString` | written with its name |
| `null` or an empty text, read as a number of a primitive type | refused | 0 |
| a property the class does not have | left out | refused |

A Kotlin data class needs `jackson-module-kotlin` on the class path, which the adapter does not bring (`VariablesConvertersTest`). A bean of the type `VariablesConverter` replaces both mappers; it writes a map, reads a map, and reads a single value as a type that is asked for (`ZenBpmAutoConfigurationTest`).

# Message Correlation

`correlateMessage` publishes a message with its name, its correlation key and its payload. The restrictions `tenantId` and `withoutTenantId` have no effect. Any other one is refused before the message is sent, `messageId` and `messageTTL` included (`CorrelationApiImplTest`).

| What the engine says | What it means | The future |
|---|---|---|
| an instance took the message | It waited for the name and the key, or for the name without a key. | succeeds |
| the message started an instance | Nothing waited for the name and the key, and a process begins with the message. | succeeds, with a warning in the log |
| `404` | Nothing waits for it, or a step behind the message failed. | fails with `ZenBpmException.NotWaiting` |
| `500` | A step behind the message failed. Or the message was too large, or the instance had failed at a step before, also in another branch. | fails with `ZenBpmException.Permanent` |
| no answer, or one without an outcome | Nobody knows what the message did. | fails with `ZenBpmException.OutcomeUnknown` |
| the engine could not be reached | Nothing was sent. The adapter tries again for `engine.command-retry-time`. | succeeds if it gets through, and else fails with `ZenBpmException.Unavailable` |

`CorrelationApiIT`, `CorrelationApiImplTest` and `ZenBpmErrorsTest` hold the table.

- **The payload arrives without an output mapping** at the event. With one, only what the mapping names does. That is the opposite of a completion (`CorrelationApiIT`).
- **The correlation key has to be a string.** In the model `=string(order)` makes one of a number (`CorrelationApiIT`).
- **A failure does not prove that the message had no effect,** and the text of the exception says so. Look at the instance before you send the message again (`CorrelationApiIT`).
- **`correlation.retry-window`** is for an application that may send a message before its process waits for it. A `404` is then published again until something takes the message or the window closes. Each repetition is one message more. Where a step behind the message fails, it can leave another failed instance each time, or start a second process (`CorrelationApiIT`).

# Decisions

`evaluateDecision` evaluates the latest version of the decision named by `decisionRef`. The restriction `processDefinitionVersionTag` selects the latest version with this tag, `tenantId` and `withoutTenantId` have no effect, and any other one is refused (`EvaluateDecisionApiImplTest`, `EvaluateDecisionApiIT`).

What the result gives depends on the model:

| Decision | Result of the engine | `asType` | `asMap` | `asList` |
|---|---|---|---|---|
| table, one output with a name | `{"discount":20}` | 20 | the object | fails |
| table, several outputs | `{"discount":20,"reason":"high"}` | the object, as a class | the object | fails |
| table, one output without a name | `20` | 20 | fails | fails |
| `RULE ORDER`, and `COLLECT` without an aggregation | a list, also of one rule or none | the whole list | fails | one output for each rule, each like those above |
| `COLLECT` with an aggregation | like a table with one output | the value | the object, if the output has a name | fails |
| literal expression, context | the value | the value | the object, if it is one | the list, if it is one |
| no rule matches, in a table that gives no list | nothing | `null` | `null` | an empty list |
| an aggregation of no rule | `{"discount":null}`, for `COUNT` 0 | `null`, or 0 | the object | fails |

"Fails" is an `IllegalStateException` that says the shape and the type, and nothing of the value (`DecisionEvaluationResultImplTest`, `EvaluateDecisionApiIT`).

- **`null` stays `null`**, also when a primitive type is asked for (`DecisionEvaluationResultImplTest`).
- **The text of a failed evaluation can hold every variable of the payload.** Do not log it where that data must not go (`EvaluateDecisionApiIT`).

# Task Subscription Restrictions

`taskDescriptionKey` is the job type for a service task, and required. For a user task it is the id of the element, and `null` matches every user task (`ZenBpmTaskSubscriptionApiImplTest`).

`payloadDescription` selects the variables a handler of a service task or a user task gets: all of them with `null`, none with an empty set, and else those it names (`ServiceTaskDeliveryIT`, `UserTaskDeliveryIT`).

| Restriction | Service tasks | User tasks |
|---|---|---|
| `processInstanceId`, `processDefinitionId`, `processDefinitionKey`, `businessKey` | matched | matched |
| `activityId` | matched | matched |
| `activityInstanceId`, `executionId` | matched, for one more request for each task | matched |
| `workerLockDurationInMilliseconds` | how long the job is locked at a time | no effect |
| `tenantId`, `withoutTenantId` | no effect; both together are refused | no effect; both together are refused |

A restriction is compared with the entry of the same name in the meta of the task (`ServiceTaskMatchingIT`, `UserTaskDeliveryIT`). One that is not in the table is refused when the application subscribes (`ZenBpmTaskSubscriptionApiImplTest`).

- **When several subscriptions accept a task,** the oldest gets it (`SubscribingServiceTaskDeliveryTest`).
- **Subscriptions of one job type share its lock time,** and the longest counts (`SubscribingServiceTaskDeliveryTest`).
- **A service task that no subscription accepts** goes back to the engine, so that another application can take it, and comes again after a growing pause (`ServiceTaskMatchingIT`).

# Task Information

`TaskInformation.getMeta()` has text values only. An entry without a value is left out.

| Key | Service tasks | User tasks | Description | Example |
|---|---|---|---|---|
| `activityId` | yes | yes | Id of the BPMN element. | `approve` |
| `activityInstanceId`, `executionId` | only for a subscription restricted by one of them | yes | Key of the element instance, the same in both. | `6917529027641081879` |
| `processInstanceId` | yes | yes | Key of the instance, as the start returned it. A task in a sub-process or in a multi-instance element names the instance around it, and one in a called process the called instance. | `6917529027641081856` |
| `processDefinitionKey` | yes | yes | Id of the BPMN process. | `approval` |
| `processDefinitionId` | yes | yes | Key of the definition at the engine. | `6917529027641081801` |
| `businessKey` | yes | yes | Business key of the instance, if it has one. | `order-1` |
| `creationDate` | yes | yes | When the task was created. | `2026-12-29T10:00:00Z` |
| `assignee` | no | yes | Who the task is assigned to, if somebody is. | `kermit` |
| `topicName` | yes | no | The job type. | `charge` |
| `retries` | yes | no | How many attempts are left. | `3` |
| `header.<name>` | yes | yes | The task header with this name in the model. | `header.form` |
| `reason` | yes | yes | `create`, `assign`, `update`, `complete` or `delete`. | `create` |

`ServiceTaskMatchingIT`, `SubscribingServiceTaskDeliveryTest` and `UserTaskDeliveryIT` hold the table. `taskId` is the key of the job.

# Deviations

What an application notices that comes from the Process Engine API or from another engine. Whoever moves an application from Camunda 8 meets the first ones first.

## The first ones to meet

**The payload of a completion reaches the process only through output mappings.** ZenBPM hands on the variables that an output mapping of the task names, and no other. A task without a mapping completes without an error, and its payload does not reach the process. Declare a mapping for every variable a task hands back. A sub-process hands its variables on in the same way. (`ServiceTaskCompletionIT`, `UserTaskCompletionIT`; [gap 4][gaps])

**There are no signals.** `sendSignal` returns a future that has failed with an `UnsupportedOperationException`. A model with a signal catch, throw or boundary event is refused at its deployment. One with a signal start or end event is not: it runs as if the event had no signal. A message can take the place of a signal, but needs a correlation key and reaches one instance. (`SignalApiImplTest`, `SignalModelsIT`; [gap 1][gaps])

**A message that nothing waits for is lost.** Camunda 8 keeps it for its time to live. ZenBPM drops it, and the future fails. Send it when the process waits for it, or set `correlation.retry-window`. (`CorrelationApiIT`; [gap 6][gaps])

**Two instances cannot wait for the same message with the same key.** The second one has an incident, although its start was answered like any other. (`CorrelationApiIT`; [gap 28][gaps])

**A task has one attempt unless the model says otherwise.** Its first failure is an incident then. Set `retries` at the task in the model, or `JOBS_DEFAULT_RETRIES` at the engine. (`ServiceTaskFailureIT`; [gap 14][gaps])

**User tasks have an assignee and nothing else.** There are no candidate users and groups, no due date and no follow-up date, no priority and no form key. The commands that change them throw an `UnsupportedOperationException`. (`ZenBpmUserTaskModificationApiImplTest`, `UserTaskModificationIT`; [gap 10][gaps])

## Around every API

**There are no tenants.** A tenant on a command or a subscription is accepted and has no effect, without an error or a warning. Applications that pass different tenants share definitions, instances and tasks. (`DeploymentApiIT`, `StartProcessApiIT`, `CorrelationApiIT`, `EvaluateDecisionApiIT`, `ServiceTaskMatchingIT`; [gap 2][gaps])

**An error does not always mean that nothing happened.** A start, a message or a BPMN error can be answered with an error because a later step of the process failed. The instance may exist then, and the message may be used up. When no answer comes at all, the future fails with `ZenBpmException.OutcomeUnknown`, and the adapter does not repeat the start or the message. It tries again only what it could not send at all. (`StartProcessApiIT`, `CorrelationApiIT`, `ServiceTaskFailureIT`, `ZenBpmErrorsTest`; [gap 25][gaps])

**Large numbers and large payloads.** The engine computes with 64-bit floats, so a whole number above 2<sup>53</sup> comes back rounded; send it as a text. A command with more than 4 MiB of variables fails its future. A user task whose variables are that large is not delivered, and a warning says so. (`ServiceTaskCompletionIT`, `CorrelationApiIT`, `EvaluateDecisionApiIT`, `UserTaskDeliveryIT`; [gap 21][gaps])

**The engine answers before everything has happened.** Sub-processes and called processes run on after the answer to a start, a completion or a message. An application that reads right after it may find the instance on its way. A process test waits for that. (`ZenBpmRuntimeApisIT`; [gap 38][gaps])

**In a cluster a read may be older than the last write.** The adapter looks again for a short time where it reads behind a write: at a start at an element, for the instance of a task, and for the payload of a user task. (`StartProcessApiImplTest`, `JobEnricherTest`, `ZenBpmUserTaskModificationApiImplTest`; [gap 23][gaps])

**The engine checks no credentials and speaks no TLS.** Whoever reaches it may do everything. Put a proxy in front of it, and see [the configuration](#configuration-overview) for how the adapter speaks to one. (`ZenBpmRestClientIT`, `ZenBpmRestClientTest`, `ZenBpmJobStreamTest`; [gap 3][gaps])

**A command cannot be tried out.** One with the execution mode `PREFLIGHT_CHECK` is refused, except for a signal, whose future fails as always. (`EngineCommandsTest`, `SignalApiImplTest`)

## Around deployment and start

**A bundle is deployed file by file.** When one fails, those before it stay deployed, and the text of the exception names them. There is no time of a deployment. An older file that is sent again becomes the latest version once more, a process only without a version tag. (`DeploymentApiIT`, `DeploymentApiImplTest`; [gap 18][gaps])

**Not every BPMN element is known to the engine.** A model with a script task, a task without a type, a complex gateway, a transaction or an ad-hoc sub-process is refused at its deployment, and so is one with a catch or a boundary event for a condition, an escalation, a compensation or a cancellation. *Others are left out without an error:* a start or an end event of such a kind runs as a plain one, and a task with a loop marker runs once. The engine's documentation has [the elements it knows](https://github.com/pbinitiative/zenbpm/blob/main/docs/reference/bpmn/supported-elements/index.mdx). (`DeploymentApiIT`; [gap 22][gaps])

**A file holds one process.** The engine would make one process of several without saying so. The adapter refuses such a file and names its processes. An empty pool in front of the process is accepted. (`DeploymentApiIT`, `DeploymentApiImplTest`; [gap 32][gaps])

**A message can start one process only.** The deployment of a second process that begins with the same message fails. Its definition is stored all the same, and the message does not reach it. Deploy it again when the name is free. (`DeploymentApiIT`; [gap 35][gaps])

**A start at an element takes the version that was the latest a moment ago.** The adapter asks for it first, with a request of its own. There is no start by message at an element: `StartProcessByMessageAtElementCmd` is refused. (`StartProcessApiIT`, `StartProcessApiImplTest`; [gap 19][gaps])

**A business key can be given only at a start by definition.** At an element and by message the restriction is refused. (`StartProcessApiIT`; [gap 29][gaps])

## Around messages

**A correlation key that matches nothing is ignored.** The message then starts a process that begins with it, which the log has a warning of. Or it goes to an instance that waits for the name without a key or with an empty one, and nobody is told. Do not share a message name between a start event and a catch event, or between events with and without a key, and never let a key be empty. (`CorrelationApiIT`; [gap 7][gaps])

**A correlation key has to be a string.** An instance whose key is a number, or missing, has an incident when it reaches the event. (`CorrelationApiIT`; [gap 34][gaps])

**An instance that failed at a step takes no message,** also not in another branch. The future fails, and the message is lost. Resolve the incident and send it again. An instance in which only a task has run out of its retries is still active, and takes messages. (`CorrelationApiIT`; [gap 36][gaps])

## Around service tasks

**A subscription needs a job type.** One without a `taskDescriptionKey` is refused. The id of an element in its place is accepted and receives nothing, unless the job type has the same name. (`ZenBpmTaskSubscriptionApiImplTest`, `ServiceTaskDeliveryIT`; [gap 24][gaps])

**Give each application job types of its own.** A job of a shared type can go to the wrong application first, which gives it back. Each return uses up one of the pauses in the `retryBackoff` of the model. (`ServiceTaskMatchingIT`; [gap 33][gaps])

**A task may be delivered more than once.** After a broken connection, a restart of the engine or the end of an application instance, another instance gets a task that may still be in hand. The first one can still complete it. (`ServiceTaskRepeatIT`, `ZenBpmJobStreamReconnectIT`; [gap 15][gaps])

**An application instance can hold a limited number of open tasks of one type,** 1000 unless `JOB_MANAGER_MAX_ACTIVE_JOBS_CAP` of the engine says otherwise. No further task of the type comes until one ends. The adapter warns once when it would have to ask for more than 1000, whatever the engine allows. (`JobLockKeeperTest`, `ServiceTaskLockIT`; [gap 16][gaps])

**The end of an instance is noticed late.** A task whose instance was cancelled ends with `delete` within half a lock time. (`ServiceTaskLockIT`; [gap 26][gaps])

**A task of a multi-instance element has its item and its mapped inputs only.** Declare an input mapping for every other variable its handler needs. (`ServiceTaskDeliveryIT`; [gap 30][gaps])

**The engine sends every variable of the scope,** also when `payloadDescription` names a few. The adapter leaves out the others after they have arrived, so it saves no traffic. (`ServiceTaskDeliveryIT`; [gap 17][gaps])

**The meta of a task costs a request for each process instance,** and one more for each task when a subscription is restricted by `activityInstanceId` or `executionId`. What was read of an instance is remembered. (`SubscribingServiceTaskDeliveryTest`, `JobEnricherTest`; [gap 12][gaps])

**The engine keeps a sub-process as an instance of its own.** The adapter names the instance that was started, so the engine's own list of jobs can show another number than the meta of a task. (`ServiceTaskMatchingIT`, `UserTaskDeliveryIT`; [gap 13][gaps])

## Around user tasks

**The payload of a user task belongs to the process.** (`UserTaskModificationIT`, `UserTaskDeliveryIT`; [gap 11][gaps])

- *After `UpdatePayloadTaskCmd` an output mapping of the task still reads the old value.* The task shows the new one, so this is easily missed. Send what was changed with the completion as well.
- An input mapping onto the name of a process variable is hidden by that variable.
- A change goes to the variables of the process, or of the sub-process around the task, which other tasks see too. From a sub-process it gets out only where that maps the variable.
- At a multi-instance element all iterations see a change, and it is lost at the end. The item and the mapped inputs of an iteration cannot be changed.

**User tasks come with a delay,** and so do a new assignee and the end of a task, of one look at most as a rule. Each look lists the active user tasks of all applications. A payload that somebody else changed is not told. (`UserTaskDeliveryIT`, `UserTaskTerminationIT`; [gap 9][gaps])

**A user task beside a branch that has failed cannot be completed** until the incident is resolved. The future fails, and the task stays open. It can be ended with a BPMN error. (`UserTaskCompletionIT`; [gap 37][gaps])

## Around variables

**The variables of a BPMN error arrive without an output mapping,** all of them. With a mapping at the event that catches the error, only those it names do. For a completion it is the other way round. (`ServiceTaskFailureIT`)

**A variable whose name has a percent sign and little else cannot be deleted.** Other names with one can. (`ZenBpmRestClientIT`; [gap 31][gaps])

## Around decisions

**A single named output keeps its name.** For a `COLLECT` or `RULE ORDER` table with one output Camunda 8 returns a list of values. ZenBPM returns a list of objects with one entry each: `asType` with a simple type gives the value, and `asMap` the object. (`EvaluateDecisionApiIT`)

**Some decisions deploy and cannot be evaluated.** The hit policies `PRIORITY` and `OUTPUT ORDER`, a literal expression that is no FEEL, or a required decision that is missing fail the future of the evaluation. A table with an expression that is no FEEL is refused at the deployment, and so are a file of which nobody could evaluate anything and one with two decisions of one id. (`EvaluateDecisionApiIT`, `DeploymentApiIT`; [gap 40][gaps])

**Business knowledge models are left out.** A decision that calls one returns `null` without an error, as if no rule had matched. Put the expression into the decision, or into one it requires. (`EvaluateDecisionApiIT`; [gap 44][gaps])

**Decisions that require each other in a circle are refused.** ZenBPM cannot evaluate such a file, so do not deploy one by other means either. (`DeploymentApiIT`; [gap 41][gaps])

**A date is no date.** As the result of a decision it is an object with the inside of a library. Let the model return a text, as in `string(date("2026-12-30"))`. (`EvaluateDecisionApiIT`; [gap 42][gaps])

**A decision with a dot in its id needs a version tag.** Without one `a.b` is the decision `b` of the DMN file `a`. (`EvaluateDecisionApiIT`; [gap 43][gaps])

**An error quotes the data.** When an expression cannot be evaluated, the engine's text has all variables with their values, and the adapter passes it on. (`EvaluateDecisionApiIT`; [gap 45][gaps])

**A new DMN file that is deployed twice at the same moment** can be there in two versions with the same content, and `deploymentKey` can name one the engine does not have. This was seen in trials, and no test holds it, since no two runs are alike. ([gap 39][gaps])

## Around process tests

**`timePasses` moves the timers and not the time.** `now()`, the locks and the pause before a next attempt stay as they are. [The testing page](testing-zenbpm.md) says more. (`ZenBpmProcessTestContextIT`; [gap 20][gaps])

# Engine calls

Every call the adapter and its testing module make. `ZenBpmRestClientTest` holds the REST calls of an application to the engine's own description of its API.

| Method | Path | Used for |
|---|---|---|
| `GET` | `/system/status` | the commit of the engine, at the start |
| `GET` | `/system/health/ready` | the wait at the start, and the health |
| `POST` | `/v1/process-definitions` | deploying a BPMN file |
| `GET` | `/v1/process-definitions` | the latest version, for a start at an element |
| `GET` | `/v1/process-definitions/{processDefinitionKey}` | reading a model: a method of the client that no part of the adapter calls |
| `POST` | `/v1/dmn-resource-definitions` | deploying a DMN file |
| `POST` | `/v1/decision-definitions/{decisionId}/evaluate` | evaluating a decision |
| `POST` | `/v1/process-instances` | a start by definition |
| `POST` | `/v1/modify/start-process-instance` | a start at an element |
| `GET` | `/v1/process-instances` | process tests |
| `GET` | `/v1/process-instances/{processInstanceKey}` | the process of a task, and the payload of a user task |
| `PATCH` | `/v1/process-instances/{processInstanceKey}/variables` | changing the payload of a user task |
| `DELETE` | `/v1/process-instances/{processInstanceKey}/variables/{name}` | deleting from the payload of a user task |
| `GET` | `/v1/process-instances/{processInstanceKey}/history` | process tests |
| `GET` | `/v1/process-instances/{processInstanceKey}/incidents` | process tests |
| `POST` | `/v1/process-instances/{processInstanceKey}/cancel` | process tests: the end of a test |
| `POST` | `/system/v1/timers/advance` | process tests: `timePasses` |
| `POST` | `/v1/messages` | a correlation, and a start by message |
| `GET` | `/v1/jobs` | looking for user tasks |
| `GET` | `/v1/jobs/{jobKey}` | whether a task still waits |
| `POST` | `/v1/jobs/{jobKey}/complete` | completing a task |
| `POST` | `/v1/jobs/{jobKey}/fail` | a failure, a BPMN error, and giving a job back |
| `POST` | `/v1/jobs/{jobKey}/extend-lock` | keeping an open task locked |
| `POST` | `/v1/jobs/{jobKey}/assign` | setting and clearing the assignee |
| gRPC | `ZenBpm/JobStream` | receiving service tasks |

A call that does no harm when it is carried out twice is repeated for `engine.command-retry-time` while the engine cannot be asked. A start, a message, and a failure without the token of its delivery are repeated only when they could not be sent (`ZenBpmErrorsTest`).

[gaps]: https://github.com/pbinitiative/process-engine-adapters-zenbpm/blob/main/GAPS.md
[worker]: https://github.com/pbinitiative/process-engine-adapters-zenbpm/blob/main/examples/README.md#the-worker-with-an-annotation
[tests]: https://github.com/pbinitiative/process-engine-adapters-zenbpm/tree/main/engine-adapter
