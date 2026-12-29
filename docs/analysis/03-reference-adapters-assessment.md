# 03. What is taken from the two reference adapters

Two existing projects cover the two halves of this adapter:

- `process-engine-adapters-camunda-8` implements the same API on an engine of the same family. It shows how the
  API side is built.
- `zenbpm-vanillabp-adapter` talks to the same engine from the JVM. It shows how the engine side is built, and
  what the engine does in practice.

Neither can be used as a dependency. The first is tied to the Camunda client, the second to the VanillaBP SPI.

## 1. From the Camunda 8 adapter

Paths are relative to `process-engine-adapters-camunda-8/engine-adapter/`.

| What | Where | How it is used here |
|---|---|---|
| Module layout: core, testing, Spring Boot starter, shared test fixtures, BOM, examples | root `pom.xml` | kept, plus one client module (D3) |
| Subscription bookkeeping | `AbstractTaskSubscriptionApiImpl`, `SubscriptionRepository`, `InMemSubscriptionRepository` in `process-engine-api/api-impl` | the first two are used as they are; the in-memory repository is replaced by one that is safe for concurrent use (D8) |
| Service-task delivery | `c8-core/.../task/delivery/SubscribingServiceTaskDelivery.kt` | same steps: match restrictions, hand to the handler, fail back what does not match. It opens one worker per API subscription; here one engine subscription per job type serves all of them (D8) |
| User-task delivery by polling | `c8-core/.../task/delivery/PullUserTaskDelivery.kt` | same shape: compare each look with what was delivered; `create`, `update`, `delete` |
| Completion | `c8-core/.../task/completion/C8ExternalServiceTaskCompletionApiImpl.kt` | same shape: send the command, then deactivate the subscription and call its termination handler |
| Retry numbers for failures | `c8-core/.../task/completion/FailureRetrySupplier.kt` | not needed: without a number in the request the engine takes one retry off itself (D15) |
| Restrictions that fail closed | `getSupportedRestrictions` and `ensureSupported` in each API class | same |
| Resolving the instance of a message start | `c8-core/.../process/MessageStartInstanceResolver.kt` | not taken: ZenBPM's answer names the instance (D38) |
| Task meta keys | `c8-core/.../task/delivery/TaskInformationExtensions.kt` | same key names where the engine has the value |
| Starter properties, conditions, strategies | `c8-spring-boot-starter/.../C8AdapterProperties.kt`, `C8AdapterConditions.kt` | same structure and names, under `...adapter.zenbpm` |
| Lifecycle bindings | `c8-spring-boot-starter/.../subscription/*Binding.kt`, `schedule/*Binding.kt` | same: start at `RUNNING`, stop at `STOPPING` |
| Testing initializer | `c8-testing/.../C8ProcessTestInitializer.kt`, `C8ProcessTestContext.kt`, `C8AssertApi.kt`, `C8QueryApi.kt` | same structure over REST reads; qualifier `zenbpm` |
| Contract runners | `c8-testing/src/test/kotlin/.../C8*CompatibilityTest.kt` and `src/test/resources/contract/c8/*.bpmn` | one thin runner per suite, models under `contract/zenbpm/` |
| Log message ids | `PROCESS-ENGINE-C8-nnn` | `PROCESS-ENGINE-ZENBPM-nnn` |
| Documentation pages | `docs/reference-c8.md`, `docs/testing-c8.md`, `docs/quickstart-c8-saas.md` | same three pages, same headings, so the adapter can be listed in `process-engine-api-docs` |
| Example application | `examples/java-common-fixture`, `examples/java-c8` | ported, with a ZenBPM model |

Not taken:

| What | Why |
|---|---|
| The three other user-task strategies (`SUBSCRIPTION_REFRESHING`, `LISTENER`, global listener registration) | ZenBPM has no user-task listener and no event for a cancelled task (G9). A stream subscription to user tasks would hold locks for days and still miss terminations (VanillaBP adapter decision 12). |
| Camunda Process Test | bound to Camunda |
| Tenant handling | the engine has no tenants (G2) |
| The delayed deployment decorator of ADR 0001 | not needed as written; whether ZenBPM needs a wait after a deployment is measured in story S8.2.2 |

Known weak spots of the Camunda 8 adapter that are not copied:

- Completion calls block inside the calling thread and return a completed future. Here the future completes when
  the engine has answered.
- A job that matches no subscription is failed back with a backoff, which hides it from other workers for that
  time. Kept as it is the only choice (D10), with a pause that starts short and grows.
- `meta(instance)` throws `TODO`. Here it returns an empty `MetaInfo`.

## 2. From the VanillaBP adapter

Paths are relative to `zenbpm-vanillabp-adapter/`.

| What | Where | How it is used here |
|---|---|---|
| REST client: `java.net.http.HttpClient` and Jackson, one method per endpoint | `core/src/main/java/org/pbinitiative/zenbpmadapter/client/ZenBpmRestClient.java` | ported to Kotlin, reduced to the endpoints of [01, section 2](01-zenbpm-capabilities.md) (D4) |
| Job stream: subscribe, receive, reconnect with backoff and jitter, keepalive, re-subscribe after reconnect | `core/.../client/ZenBpmJobStream.java` | ported (D4, D8) |
| Error classification by status, method and path | `core/.../client/ZenBpmErrors.java` | ported (D7) |
| Retry of repeatable commands | `core/.../client/ZenBpmCommandRetry.java` | ported with its limits: only calls about a job and reads, never after a `500`, never past the job's lock (D7) |
| Waiting for the engine at startup, logging its commit | `core/.../client/ZenBpmEngineWait.java` | ported (D6) |
| Pinned copies of the engine contract | `core/src/main/zenbpm/api.yaml`, `core/src/main/proto/zenbpm.proto`, `bin/check-engine-copies.sh` | same files, same check (D4) |
| Engine pin by digest, and how it moves | `pom.xml` properties `zenbpm.version`, `zenbpm.commit`, `zenbpm.image`; `bin/resolve-latest-engine.sh` | same, once the pin is a release; a commit and an image built from it until then (D6) |
| Engine in tests | `engine-test-support/.../EngineUnderTest.java` | ported: Testcontainers, one node, waits for readiness, asserts the commit (D33) |
| User-task poller | `core/.../wiring/ZenBpmUserTaskPoller.java` | its findings are kept: read every page, do not take one absence as an end, do not revive an ended task, never subscribe user-task types on the stream (D17). It lists `terminated` jobs; here a missing task is read by its key instead |
| Variables written before completion | VanillaBP adapter decisions 7 and 35 | not taken: the payload goes with the completion only, and the model's output mappings decide what reaches the process (D13) |
| Transport rule: the stream delivers, REST does the rest | VanillaBP adapter decision 9 | same (D5) |
| Lock extension while work is open | `POST /jobs/{key}/extend-lock`, VanillaBP adapter GAPS 2 and 3, decisions 36 and 40 | same call with the delivery token, different trigger: here the task stays open after the handler returns (D9) |
| Cap of active jobs | VanillaBP adapter decision 37 | same: raised by the tasks that stay open (D42) |
| Shutdown | VanillaBP adapter decision 39 | same: wait for handlers once, close the stream last, fail no job the stop cut off (D30) |
| Health | VanillaBP adapter decision 58 | same: the state of the stream does not take the application down (S7.2.2) |
| Engine findings | `GAPS.md`, `docs/open-questions.md` | carried over as evidence in [../architecture/03-deviations-and-gaps.md](../architecture/03-deviations-and-gaps.md), each re-read against the pin |
| Documentation system | `docs/`, `DECISIONS.md`, `GAPS.md` | same formats (D35) |

Not taken:

| What | Why |
|---|---|
| Model rewriting before deployment (injected correlation keys, listeners, marker tasks) | VanillaBP owns the model and the aggregate. The Process Engine API deploys what it is given. |
| Outbox and redispatch probes | VanillaBP promises exactly-once handover within a transaction. The Process Engine API returns a future and promises no more than the engine does. |
| Module election, workflow modules, aggregate ids | VanillaBP concepts |
| Quarkus runtime, native image tests | later epic (E13) |
| Java, 4-space formatting, MIT licence | this project follows the bpm-crafters adapters: Kotlin, 2 spaces, and Apache-2.0 (D36; answer to question 9) |

## 3. The official Java client

`zenbpm-java-client` (`org.pbinitiative.zenbpm:zenbpm-client-core`) is a generated OkHttp and Gson REST client
with gRPC stubs, at v1.11.0 upstream.

It is not used (D4). The reasons, as of this writing:

- Its stream sends no `client_id`, does not extend locks, and has no reconnect logic the adapter could rely on.
- Its Spring starter turns every handler exception into the BPMN error `HANDLER_ERROR`
  (`zenbpm-java-client/zenbpm-spring-boot-starter`, `JobDispatcher`). The adapter needs the opposite: a failure
  with retries.
- It brings OkHttp and Gson; the adapter otherwise needs only the JDK client and Jackson.

There is no shared client: each adapter keeps its own (answer to question 14). The client sits in a module of
its own because it knows the engine and nothing of the Process Engine API.

## 4. The resulting shape

```
API side, from the Camunda 8 adapter        Engine side, from the VanillaBP adapter
------------------------------------        ---------------------------------------
StartProcessApiImpl                    -->  ZenBpmRestClient
CorrelationApiImpl                     -->  ZenBpmRestClient
SignalApiImpl (refuses)
DeploymentApiImpl                      -->  ZenBpmRestClient
EvaluateDecisionApiImpl                -->  ZenBpmRestClient
ZenBpmTaskSubscriptionApiImpl
SubscribingServiceTaskDelivery         -->  ZenBpmJobStream, ZenBpmRestClient
PullUserTaskDelivery                   -->  ZenBpmRestClient
ZenBpmServiceTaskCompletionApiImpl     -->  ZenBpmRestClient
ZenBpmUserTaskCompletionApiImpl        -->  ZenBpmRestClient
ZenBpmUserTaskModificationApiImpl      -->  ZenBpmRestClient
```
