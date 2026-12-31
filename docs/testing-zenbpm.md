---
title: Testing on ZenBPM
---

`process-engine-adapter-zenbpm-testing` runs process tests written with
[process-engine-api-testing](https://github.com/bpm-crafters/process-engine-api-testing) on ZenBPM. The tests name no engine but in the
qualifier `zenbpm`, and an application can be tested on the same engine. A name such as `ZenBpmAssertApiIT` is the test of the adapter that holds what is said before it.

## Dependencies

Import the BOM of the adapter, as in [the quickstart](quickstart-zenbpm.md#create-the-project). It has the versions of both:

```xml
<dependency>
  <groupId>dev.bpm-crafters.process-engine-api-testing</groupId>
  <artifactId>process-engine-api-testing-jgiven</artifactId>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.pbinitiative.zenbpm</groupId>
  <artifactId>process-engine-adapter-zenbpm-testing</artifactId>
  <scope>test</scope>
</dependency>
```

The engine runs in a container, so Docker has to run. Until there is a release its image has to be built once, see [the quickstart](quickstart-zenbpm.md#until-the-first-release).

## Testing a process

This is a test of the process of the quickstart. It needs the model and nothing of the application: the test does the task itself.

`src/test/java/com/example/greeting/GreetingProcessTest.java`:

```java
package com.example.greeting;

import dev.bpmcrafters.processengineapi.testing.config.UseProcessTestInitializer;
import dev.bpmcrafters.processengineapi.testing.jgiven.ActionStage;
import dev.bpmcrafters.processengineapi.testing.jgiven.AssertStage;
import dev.bpmcrafters.processengineapi.testing.jgiven.ProcessScenarioTest;
import org.junit.jupiter.api.Test;

import java.util.Map;

@UseProcessTestInitializer(qualifier = "zenbpm")
class GreetingProcessTest extends ProcessScenarioTest<GreetingProcessTest.Actions, GreetingProcessTest.Assertions> {

  @Test
  void theProcessEndsWithAGreeting() {
    given()
      .processIsDeployed("greeting.bpmn");
    when()
      .processIsStartedByDefinition("greeting", Map.of("name", "Kermit"))
      .and()
      .externalTaskIsCompleted("greet", Map.of("greeting", "Hello Kermit"));
    then()
      .processIsFinished()
      .and()
      .processHasPassedInOrder("asked", "greet", "greeted")
      .and()
      .processPayloadContains(Map.of("greeting", "Hello Kermit"));
  }

  static class Actions extends ActionStage<Actions> {}

  static class Assertions extends AssertStage<Assertions> {}
}
```

The same in Kotlin:

```kotlin
@UseProcessTestInitializer(qualifier = "zenbpm")
class GreetingProcessTest : ProcessScenarioTest<GreetingActions, GreetingAssertions>() {

  @Test
  fun `the process ends with a greeting`() {
    given {
      processIsDeployed("greeting.bpmn")
    }
    whenever {
      processIsStartedByDefinition("greeting", mapOf("name" to "Kermit"))
      externalTaskIsCompleted("greet", mapOf("greeting" to "Hello Kermit"))
    }
    then {
      processIsFinished()
      processHasPassedInOrder("asked", "greet", "greeted")
      processPayloadContains(mapOf("greeting" to "Hello Kermit"))
    }
  }
}

open class GreetingActions : ActionStage<GreetingActions>()

open class GreetingAssertions : AssertStage<GreetingAssertions>()
```

An action such as `externalTaskIsCompleted` waits for its task. A test that wants its own handler to do the work subscribes it, as an application does.

## Testing an application

Here the application starts with its own handlers, on the engine the process tests use as well. `ZenBpmEngineContainer.shared()` starts it once for all tests of the JVM.

`src/test/java/com/example/greeting/GreetingApplicationTest.java`:

```java
package com.example.greeting;

import org.junit.jupiter.api.Test;
import org.pbinitiative.zenbpm.processengineapi.adapter.client.ZenBpmRestClient;
import org.pbinitiative.zenbpm.processengineapi.adapter.testcontainer.ZenBpmEngineContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** The application with its own handlers, on the engine the process tests use as well. */
@SpringBootTest
// Ends the application behind this class. Otherwise its handlers would take the tasks of the process tests.
@DirtiesContext
class GreetingApplicationTest {

  @DynamicPropertySource
  static void engine(DynamicPropertyRegistry properties) {
    ZenBpmEngineContainer engine = ZenBpmEngineContainer.shared();
    properties.add("dev.bpm-crafters.process-api.adapter.zenbpm.engine.rest-address", engine::getRestAddress);
    properties.add("dev.bpm-crafters.process-api.adapter.zenbpm.engine.grpc-address", engine::getGrpcAddress);
  }

  @Autowired
  GreetingProcess process;

  @Autowired
  ZenBpmRestClient engine;

  @Test
  void theApplicationGreets() {
    long instance = Long.parseLong(process.start("Piggy"));

    await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
      assertThat(engine.instance(instance).getVariables()).isEqualTo(Map.of("name", "Piggy", "greeting", "Hello Piggy")));
  }
}
```

- **End an application behind its tests,** as `@DirtiesContext` does here. Spring keeps a test context for later, and the handlers of that application go on: they take the tasks of the process tests on the same engine.
- **A context that Spring paused delivers nothing any more** (`ZenBpmHealthIT`). Spring pauses a context it keeps when a test class with another one comes. Where several test classes with different contexts need their deliveries, set `spring.test.context.cache.pause=never` in `src/test/resources/spring.properties`.
- **A test without an engine** sets the property `enabled` of the adapter to `false`. There is no bean of the adapter then (`ZenBpmAdapterPropertiesTest`), so no `StartProcessApi` and no other API either. The test brings those the application injects, for example with `@MockitoBean`.

## Settings

They are given as `configuration` of `@UseProcessTestInitializer`, or by a property provider named there, as in `@UseProcessTestInitializer(qualifier = "zenbpm", configuration = ["zenbpm.timeout=PT30S"])`; Java takes the text without the brackets. A system property is none.

| Setting | Meaning | Default |
|---|---|---|
| `zenbpm.image` | the image of the engine | the one this version of the adapter is tested against |
| `zenbpm.rest-address`, `zenbpm.grpc-address` | an engine that already runs, as `http://host:port` and `host:port`. Both or neither, and not together with an image | a container |
| `zenbpm.test-mode` | whether that engine runs with `CLUSTER_ENGINE_TEST_MODE=true`, so that a test may move its timers | `false` |
| `zenbpm.timeout` | how long an assertion waits. Also how long the start of a test waits for an engine that already runs or whose image is named, how long a command is repeated while the engine cannot be reached, and how long an operation waits for what it set off. A request that has begun by then may take ten seconds more. So do not make it short for quick failures alone | `PT15S` |
| `zenbpm.poll-interval` | the time between two attempts of an assertion | `PT0.1S` |
| `zenbpm.user-task-job-types` | the job types whose user tasks a handler of the test gets, separated by commas. Queries and assertions find those of every type | `user-task-type` |

A setting that begins with `zenbpm.` and is unknown is refused (`ZenBpmProcessTestSettingsTest`).

## What a test has to know

- **One engine for all tests of the JVM.** Nobody cleans it. When a test ends, the process instances it started are cancelled, with their sub-processes and the processes they called. An instance that a timer or a correlated message started is not, because nobody tells the test of it; for the same reason no assertion finds it by itself (`ZenBpmProcessTestContextIT`).
- **What a test deployed stays,** for as long as the engine runs. Only one process may begin with a message, so a second one with the same message name is refused, also in another test class ([gap 35][gaps]). Give the processes of each test message names of their own, or deploy the same process everywhere.
- **What an operation sets off is there when its future is done.** The engine answers before the sub-processes and the called processes have run, and the module waits for them, up to `zenbpm.timeout` ([gap 38][gaps]). When that is over the log has a warning, and the future succeeds all the same. It waits for two seconds only where something should follow and nothing moves, as in an instance with an incident in one branch. One thing cannot be seen: when an event sub-process gives a new value to a variable the instance had before, a test may still read the old one, so assert such a value with an assertion that is repeated (`EngineAtRestTest`). That holds for a start, a completion, a failure, a message and `timePasses` (`ZenBpmRuntimeApisIT`). A message and `timePasses`
  wait for the instances the test started, and for no other.
- **`timePasses` moves the timers and not the time.** Every timer that waits becomes due earlier, on the whole engine: those of other tests too, and those of processes that begin with one. Do not run such tests in parallel. `now()`, the pause before a next attempt and the locks stay, and a timer that is created afterwards waits its full time, so two timers one after the other take two calls. A process that begins with an endless
  cycle starts one more instance at each call for as long as the engine runs ([gap 20][gaps]).
- **A completion reaches the process only through output mappings** ([gap 4][gaps]). A task of the model whose result the process uses has to declare them.
- **Handlers of user tasks run on the thread of the test**, while it queries or waits in an assertion, and at no other time.
- **A handler gets the tasks of others too.** Queries and assertions look into the instances of the test alone, and a subscription does not: it gets every task of its key on the engine, as that of an application does, also one that an earlier test left behind or a test beside it started. With `zenbpm.rest-address` it may complete the tasks of whoever else uses that engine.
  Give it a key of its own, or restrict it to the process with `processDefinitionKey` (`ZenBpmQueryApiIT`).
- **A query looks once.** It waits for nothing, and fails when the engine does not answer (`ZenBpmQueryApiTest`). An assertion looks until it holds.
- **Task keys.** An external task is found by its job type, a user task by the id of its element.

## What the assertions mean

An instance is meant with its sub-processes and multi-instance elements, at any depth. A process it calls is an instance of its own, and its elements are not those of the caller (`ZenBpmAssertApiIT`).

| Assertion | When it holds |
|---|---|
| `processWaitsInUserTask` | Exactly one user task fits, and it belongs to this instance. For the task of a called process use `userTaskIsSelected`. |
| `userTaskIsSelected`, `externalTaskIsSelected` | Exactly one task fits among those of the instances the test started and of the processes these called. |
| `processWaitsInElement` | The element is active and has not failed. |
| `processHasPassed` | The instance has entered each of the elements, also one where it still waits. A boundary event and an event sub-process count from when they are triggered. A step that failed at its very beginning was not passed, for example a gateway without a way out. |
| `processHasPassedInOrder` | The same, in this order. Other elements may be between them. An element of a loop may be named as often as it was passed, and a multi-instance element once for each item. |
| `processHasNotPassed` | The elements were not passed **at the moment it looks.** The instance may still be on its way to them, so assert first where it is. |
| `processIsFinished` | The instance has completed. One that was cancelled fails the assertion at once, and one with an incident when the time is over. |
| `processHasIncidents` | There is an incident, or there was one that is resolved. |
| `processPayloadContains`, `selectedTaskPayloadContains` | The variables have these values when it looks. It does not wait. |

- **The others wait** for up to `zenbpm.timeout`, unless they can never hold any more. The text of a failure says where the instance stands (`ZenBpmAssertApiIT`).
- **A restriction** that does not fit the instance fails the assertion. `activityId`, `activityInstanceId` and `executionId` restrict tasks, incidents and `processWaitsInElement`, and are refused elsewhere. A tenant has no effect (`ZenBpmAssertApiIT`).
- **The payload of a user task** is the one its handler would get now (`ZenBpmPayloadApiIT`).

## The contract

The adapter runs the compatibility suites of `process-engine-api-testing-contract` in every build. All scenarios pass, but for one:

| Suite | Scenario | On ZenBPM |
|---|---|---|
| `ExternalTaskCompatibilitySuite` | both | pass |
| `UserTaskProcessCompatibilitySuite` | both | pass |
| `UserTaskAssignmentCompatibilitySuite` | both | pass |
| `AlternateStartCompatibilitySuite` | both | pass |
| `TimerCompatibilitySuite` | its only one | passes, on an engine in test mode ([gap 20][gaps]) |
| `MessageAndSignalCompatibilitySuite` | "adapter correlates a message to the waiting process" | passes, with a model of its own: the suite expects the instance to wait for a signal next, and ZenBPM refuses a model with a signal catch event. A second message stands in its place ([gap 1][gaps]) |
| | **"adapter delivers a signal to the waiting process"** | **left out.** The engine has no signals ([gap 1][gaps]) |

CI lists the skipped tests by name in the summary of its job, and fails when any other test is skipped (`bin/list-skipped-tests.py`). `ContractRepetitionIT` runs the suites again on the same engine, with their scenarios in either order.

[gaps]: https://github.com/pbinitiative/process-engine-adapters-zenbpm/blob/main/GAPS.md
