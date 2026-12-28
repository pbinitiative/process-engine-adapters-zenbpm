# Epic 02: Engine client

**Goal.** A Kotlin client for the calls of
[analysis 01, section 2 and 3](../analysis/01-zenbpm-capabilities.md), ported from the VanillaBP adapter.

**Done when.** Every call runs against the pinned engine in a test, errors come back classified, and the stream
delivers jobs again after the engine restarts.

**Contract references.** D4, D5, D7, D8. G12, G15, G23.

**Source to port.** `zenbpm-vanillabp-adapter/core/src/main/java/org/pbinitiative/zenbpmadapter/client/`. Read
its decisions 3, 9, 10, 30 and 73 before changing behaviour while porting.

## F2.1 REST

### S2.1.1 DTOs and JSON

- [ ] **Depends on:** S1.2.2.

**Instructions**

1. Write Kotlin data classes for the answers the adapter reads: process instance, process definition, job, page, error, decision result. Keys are `Long`.
2. Configure Jackson to ignore unknown fields, so that a newer engine does not break parsing.
3. Record one real answer of each call as a test resource.

**Tests**

- Each recorded answer parses.
- An answer with an unknown field parses.

### S2.1.2 REST calls

- [ ] **Depends on:** S2.1.1.

**Instructions**

1. Port `ZenBpmRestClient`: one method per endpoint of analysis 01, section 2, on `java.net.http.HttpClient`.
2. Leave out the endpoints the VanillaBP adapter uses and this adapter does not.
3. Add the calls the VanillaBP adapter does not have: `POST /modify/start-process-instance`, `POST /jobs/{key}/assign`, `DELETE /process-instances/{key}/variables/{name}`, `POST /dmn-resource-definitions`, `POST /decision-definitions/{id}/evaluate`, `GET /process-instances/{key}/history`, `GET /process-instances/{key}/incidents`.
4. Send configured fixed headers with every call (D34).

**Tests**

- One engine test per method.
- A convention test: every path the client calls exists in the pinned `api.yaml`.

### S2.1.3 Error classification and retry

- [ ] **Depends on:** S2.1.2.

**Instructions**

1. Port `ZenBpmErrors` and `ZenBpmCommandRetry`. The classes are those of [architecture 01, section 6](../architecture/01-architecture.md).
2. Map each class to an exception type of the client.
3. Add a helper that repeats a read until a predicate holds or a deadline passes, for reads behind a write (G23).

**Tests**

- Each class is produced from a real engine answer: completing a completed job, failing an unknown job, publishing a message nothing waits for, starting an unknown process.
- A repeatable error is repeated and then succeeds: stop and start the engine container during a command.
- A read right after a write is found within the deadline. Record the delay seen; this measures G23.

## F2.2 The job stream

### S2.2.1 Subscribe and receive

- [ ] **Depends on:** S2.1.2.

**Instructions**

1. Generate gRPC stubs from the pinned `zenbpm.proto`.
2. Port `ZenBpmJobStream`: open with `client_id` metadata, send a subscription per job type with lock duration and active-job cap, hand each `WaitingJob` to a listener, send unsubscriptions.
3. Subscriptions added while the stream is open are sent at once.

**Tests**

- A job of a subscribed type arrives with its variables and headers.
- A job of another type does not arrive.
- After an unsubscription no further job of that type arrives.
- A second stream with the same client id is refused.

### S2.2.2 Reconnect

- [ ] **Depends on:** S2.2.1.

**Instructions**

1. Port the reconnect logic: backoff from 1 s doubling to 30 s with jitter, every subscription re-sent, keepalive no more often than the engine allows.
2. Expose the connection state for the health indicator of S7.2.2.

**Tests**

- With a local gRPC server: the stream reconnects after the server closes the call, and re-sends its subscriptions.
- With the engine: jobs arrive again after the container is restarted.

### S2.2.3 Lock extension

- [ ] **Depends on:** S2.2.1.

**Instructions**

1. Add `extendLock(jobKey, duration, clientId)` over REST.
2. Classify `409` as a lost lock.

**Tests**

- A job extended beyond its first lock time is not pushed to a second client.
- A job whose lock lapsed is pushed to a second client, and extending it from the first answers with a lost lock.
