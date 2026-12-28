# Epic 07: Spring Boot starter

**Goal.** An application gets every API as a bean from one dependency and a few properties, and delivery follows
the process application lifecycle.

**Done when.** A Spring Boot test context with the starter and an engine container exposes all API beans,
delivers nothing before `RUNNING`, and closes the stream at `STOPPING`.

**Contract references.** D30, D32, D34. [Architecture 01, section 7](../architecture/01-architecture.md) for the
properties.

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-spring-boot-starter/`.

## F7.1 Wiring

### S7.1.1 Properties and conditions

- [ ] **Depends on:** S4.1.1. The prefix is settled by the answer to question 12 (D30).

**Instructions**

1. Write `ZenBpmAdapterProperties` with the properties of architecture 01, section 7, as constructor-bound Kotlin classes with documentation comments.
2. Write the conditions: adapter enabled only when `enabled` is set; one condition per delivery strategy.
3. Generate configuration metadata.

**Tests**

- The context fails to start when a delivery strategy is missing.
- With `enabled` absent, no adapter bean exists.

### S7.1.2 Auto-configuration

- [ ] **Depends on:** S7.1.1, and the API implementations of E03 to E06.

**Instructions**

1. `ZenBpmClientAutoConfiguration`: the REST client and the stream from the properties.
2. `ZenBpmAdapterAutoConfiguration`, ordered before `ProcessApplicationLifecycleAutoConfiguration`: the API beans with qualifiers `zenbpm-start-process-api` and so on; `InMemSubscriptionRepository` when none is present; every bean replaceable.
3. Register both in `AutoConfiguration.imports`.
4. Use the application's `ObjectMapper` when one is present (D31).

**Tests**

- Each API interface resolves to one bean.
- With strategy `CUSTOM` for user tasks, no user-task delivery bean and no user-task completion bean exists.
- With strategy `DISABLED` for user tasks, no user-task delivery bean exists, and the completion and modification beans do.
- A bean of the application's own replaces the adapter's.

## F7.2 Lifecycle and operation

### S7.2.1 Lifecycle bindings

- [ ] **Depends on:** S7.1.2.

**Instructions**

1. `SubscribingServiceTaskDeliveryBinding`: open the stream and subscribe at `RUNNING`; unsubscribe, stop the lock keeper and close at `STOPPING`.
2. `ScheduledUserTaskDeliveryBinding`: schedule the looks at `RUNNING`; cancel at `STOPPING`. No `@EnableScheduling`, no `@Async`.
3. A second `RUNNING` must not open a second stream or schedule.

**Tests**

- With the lifecycle driven by hand: a task created before `RUNNING` is delivered only after it.
- After `STOPPING` the stream is closed and no look runs.
- A subscription registered at `SUBSCRIPTION_REGISTRATION` is part of the first set of stream subscriptions.

### S7.2.2 Startup check and health

- [ ] **Depends on:** S7.2.1.

**Instructions**

1. At `INFRASTRUCTURE_READY`: wait for the engine up to a configured time; log its version and commit; warn when the commit is not the tested one (D6).
2. A health indicator: up when the engine answers and the stream is connected.

**Tests**

- The log names the engine's commit.
- The health indicator is down while the engine container is stopped and up again after it returns.
