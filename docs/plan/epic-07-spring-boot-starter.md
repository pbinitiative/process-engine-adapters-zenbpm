# Epic 07: Spring Boot starter

**Goal.** An application gets every API as a bean from one dependency and a few properties, and delivery follows
the process application lifecycle.

**Done when.** A Spring Boot test context with the starter and an engine container exposes all API beans,
delivers nothing before `RUNNING`, and closes the stream at `STOPPING`.

*Met on 2026-12-30.* The first part needs no engine, the other two are tested on it:

- exposes all API beans: `ZenBpmAutoConfigurationTest`, "every API is there once, under a name like those of the other adapters". The evaluation of decisions follows in S9.1.2. `TaskObserversIT` uses them on the engine.
- delivers nothing before `RUNNING`: `DeliveryLifecycleIT`, "tasks that wait already are delivered at RUNNING and not before, however the application subscribes"
- closes the stream at `STOPPING`: `DeliveryLifecycleIT`, "the lifecycle stops the deliveries at STOPPING, and nothing goes on after that", and `DeliveryStopIT` for what still runs then

**Contract references.** D30, D32, D34, D39. [Architecture 01, section 7](../architecture/01-architecture.md) for the
properties.

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-spring-boot-starter/`.

## F7.1 Wiring

### S7.1.1 Properties and conditions

- [x] **Depends on:** S4.1.1. The prefix is settled by the answer to question 12 (D30).

**Instructions**

1. Write `ZenBpmAdapterProperties` with the properties of architecture 01, section 7, as constructor-bound Kotlin classes with documentation comments.
2. Write the conditions: adapter enabled only when `enabled` is set; one condition per delivery strategy.
3. Generate configuration metadata.

**Tests**

- The context fails to start when a delivery strategy is missing.
- With `enabled` absent, no adapter bean exists.

**Fit check and decisions, 2026-12-30** (decided by the Implementor)

- *Dependencies.* The lifecycle declares Spring Boot as optional and nothing brought `kotlin-reflect`, so the starter now depends on `spring-boot-starter` and `kotlin-reflect`, both in the versions of the module (`dependency:tree`: Kotlin 2.4.21, Spring Boot 4.1.0). A consumer with
  Spring Boot's BOM gets its Kotlin 2.3.21 for both Kotlin jars, which is newer than the 2.2 the adapter is compiled for.
- *Instruction 3, metadata.* It is written by hand and not generated. kapt would add a processor to the build and still write wrong defaults, which a second file would have to correct. The test compares names, types and defaults with the class.
- *Conditions.* They bind the one property instead of comparing its text, so every spelling Spring Boot accepts for an enum counts for the bean as well as for the property. A value that is no strategy is left to the binding, whose message names the origin and the valid values.
- *Messages.* `ZenBpmPropertyException` and its failure analyzer. The rules stay where they were: each property is handed alone to `ZenBpmClientConfiguration` or `ServiceTaskDeliveryConfiguration`.

**Evidence.** `ZenBpmAdapterPropertiesTest` (26 tests), which reads what Spring Boot prints, and `ZenBpmAdapterConditionsTest` (6). Ten mutants, nine killed. The one that lives takes the order from the failure analyzer: without it the class
path decides whether Spring Boot's own comes first, and in the tests it does not.

### S7.1.2 Auto-configuration

- [x] **Depends on:** S7.1.1, and the API implementations of E03 to E06. The decision bean follows in S9.1.2.

**Instructions**

1. `ZenBpmClientAutoConfiguration`: the REST client and the stream from the properties.
2. `ZenBpmAdapterAutoConfiguration`, ordered before `ProcessApplicationLifecycleAutoConfiguration`: the API beans with qualifiers `zenbpm-start-process-api` and so on; `ConcurrentSubscriptionRepository` when none is present; every bean replaceable.
3. Collect the application's `TaskExecutionObserver` beans: pass them to the subscription API and wrap the completion APIs in `ObservedServiceTaskCompletionApi` and `ObservedUserTaskCompletionApi`.
4. Register both in `AutoConfiguration.imports`.
5. Use the application's `ObjectMapper` when one is present (D31).

**Tests**

- Each API interface of E03 to E06 resolves to one bean.
- An observer bean of the application is told of a delivery, a completion and a termination.
- With strategy `CUSTOM` for user tasks, no user-task delivery bean and no user-task completion bean exists.
- With strategy `DISABLED` for user tasks, no user-task delivery bean exists, and the completion and modification beans do.
- A bean of the application's own replaces the adapter's.

**Note from E03, 2026-12-29.** The API implementations take one `EngineCommands`, built from the client, a `ZenBpmCommandRetry` with
`engine.command-retry-time`, and an executor of its own. That executor is one virtual thread per command and no bounded pool, also not the application's
`TaskExecutor` (decision 39). The starter owns it and ends it before the client is closed.

**Note from E04, 2026-12-30.** What the service tasks consist of, and what has to be shared:

- `ServiceTaskDeliveryConfiguration` holds the properties `service-tasks.*`, with the defaults of architecture 01, section 7, and refuses what cannot work, also a time longer than a year. The lock time should be several times the
  request timeout (decision 9).
- One `OpenDeliveries` goes to both `SubscribingServiceTaskDelivery` and `ZenBpmServiceTaskCompletionApiImpl`. With two, no completion would end a task. The same `retry-timeout-in-seconds` goes to both as well.
- `SubscribingServiceTaskDelivery` takes the stream unopened, the client id the stream was made with, `EngineCommands.calls`, and the repository. It is a `TaskSubscriptionListener`, and the list of those is what
  `ZenBpmTaskSubscriptionApiImpl` takes. It owns its handler pool and its timer.
- The repository has to be safe for concurrent use. `InMemSubscriptionRepository` of the API is not, so `ConcurrentSubscriptionRepository` replaces it.
- With strategy `CUSTOM` there is no delivery of the adapter, so `OpenDeliveries` stays empty. The completion then sends its commands without a token and calls no termination handler, which is left to the application.
- `ObservedServiceTaskCompletionApi` wraps the completion. The observers of a delivery and a termination go into the constructor of the subscription API.

**Note from E05, 2026-12-30.** `correlation.retry-window` goes into the parameter `retryWindow` of `CorrelationApiImpl`, which refuses a negative one and one of more than
a year. The documentation comment of the property has to say what a window can do: each repetition is one message more, and can start an instance or leave one more failed
instance behind (decision 25). An open window ends with an interrupt or when the future is done, so the executor of the commands has to be ended with `shutdownNow()`;
`close()` would wait for the window. The new beans are `CorrelationApiImpl` and `SignalApiImpl`; the second takes nothing at all, not even the engine. There are no properties
`start-by-message.*` (decision 38).

**Fit check and decisions, 2026-12-30** (decided by the Implementor)

- *User tasks with `CUSTOM`.* The story wants no completion bean. There are both beans, completion and modification, with every strategy: they need no delivery (note from E06), and an application that injects one would not start without it. The test is: no delivery bean, both APIs there, and a
  bean of the application's own wins. Decision 17.
- *Instruction 5, the mapper.* Spring Boot 4 has a `JsonMapper` of Jackson 3, and an `ObjectMapper` of Jackson 2 only on request. The starter has a converter for Jackson 3, and the order is in decision 31, with what differs between the two.
- *What the adapter leaves alone.* No bean of a general type, the names of the beans, the circle of an observer that completes tasks, and the end of the commands: decision 47.
- *The commands* end with their bean and not at `STOPPING`, because the web server ends later. `ZenBpmEngineConnection` waits five seconds for them.

**Evidence.** `ZenBpmAutoConfigurationTest` (12 tests), `VariablesConvertersTest` (10, each promise with both versions of Jackson), `ZenBpmEngineConnectionTest` (2) and, on the engine, `TaskObserversIT` (2). 17 mutants, 16 killed. The one that lives takes
`@ConditionalOnClass` from the converter of Jackson 3: the condition on the bean behind it says no as well when the class is missing. A first version of the test for `engine.command-retry-time` let its mutant live, because AssertJ's `failsWithin` also holds for a future that is not done in time.

## F7.2 Lifecycle and operation

### S7.2.1 Lifecycle bindings

- [x] **Depends on:** S7.1.2.

**Instructions**

1. `SubscribingServiceTaskDeliveryBinding`: open the stream and subscribe at `RUNNING`; at `STOPPING` unsubscribe every type, wait up to `service-tasks.shutdown-grace` for running handlers, stop the lock keeper, close the stream last. A handler that throws after the stop began fails no job (D30).
2. `ScheduledUserTaskDeliveryBinding`: schedule the looks at `RUNNING`; cancel at `STOPPING`. No `@EnableScheduling`, no `@Async`.
3. A second `RUNNING` must not open a second stream or schedule.

**Tests**

- With the lifecycle driven by hand: a task created before `RUNNING` is delivered only after it.
- After `STOPPING` the stream is closed and no look runs.
- A handler that runs when the stop begins finishes and completes its task, and the task is delivered once.
- A handler that the stop interrupts leaves no incident and the same number of retries.
- A subscription registered at `SUBSCRIPTION_REGISTRATION` is part of the first set of stream subscriptions.

**Note from the reviews of E02, 2026-12-29.** `ZenBpmRestClient.close()` ends the calls that wait for an answer, as if the answer was
lost. So it comes last: after the handlers have finished and the commands in flight have been answered.

**Note from E04, 2026-12-30.** `SubscribingServiceTaskDelivery.start()` and `close()` are what the binding calls; `close()` has the order of decision 30 and may be called twice. `start()` may be called once: the stream
refuses a second `open`. The commands and the client end after `close()`. A delivery that is made anew with the same `OpenDeliveries` and repository gets every task that was open as a new one (decision 30).

**Note from E06, 2026-12-30.** `PullUserTaskDelivery.refresh()` is one look, and it throws nothing that comes from the engine or a handler. A look that is due while one runs does nothing, so a fixed rate is safe. At `STOPPING`: cancel the schedule, call `close()`, then wait for the
`refresh()` that may still run in a handler, up to a grace of its own, before the commands and the client end. `close()` does not wait itself. The next delivery on the same `OpenUserTasks` must not begin before that `refresh()` has returned. `RefreshableDelivery` is what the binding needs to know.
The enum of the strategy is `UserTaskDeliveryStrategy`, whose `PROPERTY` is the full name of the property. With `DISABLED` and `CUSTOM` the starter makes no `PullUserTaskDelivery`; the strategy goes into `ZenBpmTaskSubscriptionApiImpl` as well. Give the delivery the `JobEnricher` of the service tasks, so that
both remember together. `OpenUserTasks` is one bean, shared with the completion and the modification of user tasks.
S7.1.2 wants no completion bean of user tasks with `CUSTOM`. `ZenBpmUserTaskCompletionApiImpl` and `ZenBpmUserTaskModificationApiImpl` need no delivery: without one they send their commands, remember nothing, and the completion tells the termination handler of a task the application's delivery registered in the `SubscriptionRepository`,
as in the Camunda 8 adapter. So decide there whether they are made with `CUSTOM` too. `ObservedUserTaskCompletionApi` can wrap the completion; what a look ends, or what is told after a handler returned, reaches the observers through the subscription API.

**Fit check and decisions, 2026-12-30** (decided by the Implementor)

- *A completion nobody waits for could be lost.* Shown first on the engine, without a change of the code: the handler returned while its completion was on the way, `close()` ended the stream, and another application instance got the task. `SubscribingServiceTaskDelivery.close()` now waits for the commands under way
  too, those of the application and the adapter's own, within the same grace.
- *Classes.* One class starts and stops both deliveries, `ZenBpmDeliveryLifecycle`, because the two stops share one time and the guards against a second start belong in one place. There is no `SubscribingServiceTaskDeliveryBinding`, which would only have passed two calls on. The clock for user tasks is `ScheduledUserTaskDelivery`.
- *Instruction 2, the schedule.* The time between two looks counts from the end of the first one. At a fixed rate, a handler that takes a minute would be followed by twelve looks in a row. The property keeps its name from Camunda 8.
- *Not in the story:* the first look comes at once; a thread that keeps an application without a web server alive while tasks are delivered to it, measured with JVMs of their own in both directions; a grace for user tasks is the one of the service tasks and no property of its own; paused test contexts. All in decision 30.

**Evidence.** In the core: `ServiceTaskDeliveryIT` ("a completion that is under way when the application stops ends the task, and nobody gets it again", red before the change) and 5 new tests in `SubscribingServiceTaskDeliveryTest`. In the starter: `DeliveryLifecycleIT` (8 tests: nothing before
`RUNNING` for both kinds of tasks and three ways to subscribe, the first set of subscriptions, the stop by hand, lazy initialisation, starts that fail at three moments), `DeliveryStopIT` (6: handlers that wait for their command and that do not, handlers that outlive the stop and throw or complete, the one grace),
`KeepAliveIT` (3), `ZenBpmDeliveryLifecycleTest` (5) and `ScheduledUserTaskDeliveryTest` (4). 25 mutants, all killed, the wrong order of the stop among them.

### S7.2.2 Startup check and health

- [x] **Depends on:** S7.2.1.

**Instructions**

1. At `INFRASTRUCTURE_READY`: wait for the engine up to `engine.startup-wait`; log its version and commit; warn when the commit is not the tested one (D6).
2. A health indicator: up when the engine answers over REST. The state of the stream is a detail, because a fault there would otherwise take every application instance out of service at once.

**Tests**

- The log names the engine's commit.
- The health indicator is down while an engine container of the test's own (S1.2.1) is stopped and up again after it returns.
- With REST reachable and gRPC not, the indicator is up and its details say that the stream is down.

**Fit check and decisions, 2026-12-30** (decided by the Implementor; all in decision 48 unless it says otherwise)

- *Instruction 1, the phase.* The wait is at the number below `INFRASTRUCTURE_READY`. At the phase itself a participant of the application that deploys there would run first, because participants of one phase run in the order they were registered in.
- *An engine that is not ready in time* fails the start, and one whose answer no repetition can change does so at once. The story does not say what happens.
- *An application that is closed while it waits.* Spring stops nothing that is still starting and closes the beans, so the wait ends with its bean.
- *The tested commit* is in the jar of the client, written by the build. Decision 6.
- *Instruction 2, "answers over REST".* The engine has to answer that it is ready: without a leader it answers `503` and takes no call. The phase of the lifecycle is a detail as well.
- *The reasons an engine gives for not being ready* go through the same filter for secrets as every other text of the other side; before, `ZenBpmRestClient.ready()` returned them as they came.

**Evidence.** In the client `ZenBpmEngineWaitTest` (19 tests) and, on the engine, `ZenBpmEngineWaitIT` (1). In the starter `ZenBpmHealthIndicatorTest` (6) and, on the engine, `StartupCheckIT` (4: an engine that comes later, none at all, an application that is closed while it waits, lazy initialisation), `ZenBpmHealthIT` (3: an engine that stops and
returns, REST without gRPC, a paused context) and `WithoutOptionalJarsIT` (1: a JVM without Jackson 3 and Spring Boot's health). 21 mutants, all killed; the one that made the last pause too long lived until a test asked for a time shorter than the pause.

## Answers to the reviews of E07, 2026-12-30

Three independent reviews, all complete, no blocker: fourteen distinct findings, all valid. Six changed code, a test or the build, and eight are answered in the documents.

**Changed in the code**

- *An application that was closed while it waited for the engine could go on.* Spring closes the beans while the start still runs. The wait then asked a client that was closed, and its `IllegalStateException` hid the reason; or the engine answered just then that it is ready, and the start went on in a context that was closing.
  The wait looks before and after every question whether it is still wanted. `ZenBpmEngineWaitTest` ("an application that ends does not go on with its start, also when the engine is ready"; "a client that is closed because the application ends is no failure of its own"; "a client that is closed while nobody gave
  the wait up is not taken for the end of the application"). `StartupCheckIT` closes the application during a question as well as between two.
- *The time a stop can take left out the connection of the stream,* which had five seconds of its own. It has one now, and the texts say grace and seven seconds instead of six (decision 30). No test reaches that wait: in a run of a reviewer with a network that swallowed everything, the stop did not need it.

**Changed in tests and in the build**

- *Three tests of `ZenBpmAdapterPropertiesTest` never ran.* A test method that returns a value is no test for JUnit, which only warns. They run now and pass, 29 instead of 26. The build fails in every module on a test that JUnit leaves out (`junit.platform.discovery.issue.severity.critical` in the root POM);
  it named exactly these three, and no other module has one.
- *Tests looked for threads of the adapter right after a stop,* while a thread that was told to end may take a moment. They wait for it.
- New tests for what was right and held by nothing: the stream is connected right before `STOPPING` and closed right after it (`DeliveryLifecycleIT`); no user task is looked for while the stop waits for service tasks (`ZenBpmDeliveryLifecycleTest`); `user-tasks.delivery-strategy` and `user-tasks.job-types` reach
  the subscription API (`ZenBpmAutoConfigurationTest`).

**Answered in the documents**

- After a start that failed, the version of the lifecycle the starter brings sends no `STOPPING`; the entry said it does. The adapter ends everything either way (decision 30).
- A web server ends only after the adapter, with a time of its own on top of the grace, so the default does not fit the 30 seconds of Kubernetes for every application (decision 30, README).
- Spring Boot's `liveness` is down while the start waits for the engine. A pod needs a startup probe (decision 48, README).
- `engine.startup-wait` limits when the last question begins, and an engine that is ready with that answer is taken. This stays, and decision 48 says it.
- With `enabled=false` there is no API, so a test has to bring those the application injects (decision 48, README).
- A `RefreshableDelivery` of the application's own is closed at `STOPPING` and once more by Spring. This stays, because only `close()` tells a look that runs to stop, and the interface asks for a second `close()` that does nothing (decision 30).
- Decision 30 was extended in place. What it said about the stop still holds, so it is not superseded, and it now says what it contained before. The limit for texts in decision 31 names the version of Jackson it belongs to.

Eight mutants of the fixes, all killed.

**Build** with the fixes, on four cores: `./mvnw clean verify` green, 888 unit tests and 275 engine tests, none skipped.
