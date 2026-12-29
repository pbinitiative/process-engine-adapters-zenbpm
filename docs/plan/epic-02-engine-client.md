# Epic 02: Engine client

**Goal.** A Kotlin client for the calls of
[analysis 01, section 2 and 3](../analysis/01-zenbpm-capabilities.md), ported from the VanillaBP adapter.

**Done when.** Every call runs against the pinned engine in a test, errors come back classified, and the stream
delivers jobs again after the engine restarts.

**Met on 2026-12-29.**

- *Every call runs against the pinned engine in a test*: `ZenBpmRestClientIT`, and `ZenBpmJobLockIT` for the extension of a lock.
  `ZenBpmRestClientTest` fails when a method of the client is not in the table of calls, and when a call is not in `api.yaml`.
- *Errors come back classified*: `ZenBpmErrorsIT` and `ZenBpmJobLockIT` against the engine; `ZenBpmErrorsTest` runs what no engine can be
  made to do over every call.
- *The stream delivers jobs again after the engine restarts*: `ZenBpmJobStreamReconnectIT`.

**Contract references.** D4, D5, D7, D8. G12, G15, G23, G26.

**Source to port.** `zenbpm-vanillabp-adapter/core/src/main/java/org/pbinitiative/zenbpmadapter/client/`. Read
its decisions 3, 9, 10, 30 and 73 before changing behaviour while porting.

## F2.1 REST

### S2.1.1 DTOs and JSON

- [x] **Depends on:** S1.2.2.

**Instructions**

1. Write Kotlin data classes for the answers the adapter reads: process instance, process definition, job, page, error, decision result. Keys are `Long`.
2. Configure Jackson to ignore unknown fields, so that a newer engine does not break parsing.
3. Record one real answer of each call as a test resource.

**Tests**

- Each recorded answer parses.
- An answer with an unknown field parses.

**Notes of 2026-12-29** (decided by the Implementor)

- *The JSON is Jackson 2, and the variables go through an interface of the client, `VariablesConverter`* (decision 44 in
  `DECISIONS.md`, with the versions the client is compiled against). The instructions only say "configure Jackson", and a Spring
  Boot 4 application has a Jackson 3 mapper.
- *Annotated constructors instead of `jackson-module-kotlin`*, which brings `kotlin-reflect` into every application.
- *What the contract promises has to be there.* A missing or `null` key, state or time makes the answer unreadable. A start at an
  element is the exception the engine forces: it answers `activeElementInstances: null` and no `bpmnProcessId`, although `api.yaml`
  gives it the schema of a start, so both are nullable.
- *An enum value the adapter does not know becomes `UNKNOWN`*, so that a newer engine's state does not make a page unreadable.
- *One answer per kind is recorded, by `RecordedAnswersIT` itself* (`-Dzenbpm.record`). Without the switch the same test compares
  the fields and types of the records with the running engine. The models it needs are in `adapter-testing`, with the helpers
  `TestModel` and `EngineRequests`, for the engine tests of the later epics.

**Evidence.** `EngineJsonTest` (52 tests), `JacksonVariablesConverterTest` (8), `RecordedAnswersIT` (1, 21 answers). 15 mutants, all
killed: the five settings of the mapper; last page by any partition; a short page not the last; the output of a decision optional;
`null` fields sent; root names of an application's mapper (writing, reading); the parser's text quoted; `taskHeaders` without its
default; the name of the `null` field left out.

### S2.1.2 REST calls

- [x] **Depends on:** S2.1.1.

**Instructions**

1. Port `ZenBpmRestClient`: one method per endpoint of analysis 01, section 2, on `java.net.http.HttpClient`.
2. Leave out the endpoints the VanillaBP adapter uses and this adapter does not.
3. Add the calls the VanillaBP adapter does not have: `POST /modify/start-process-instance`, `POST /jobs/{key}/assign`, `DELETE /process-instances/{key}/variables/{name}`, `POST /dmn-resource-definitions`, `POST /decision-definitions/{id}/evaluate`, `GET /process-instances/{key}/history`, `GET /process-instances/{key}/incidents`.
4. Send configured fixed headers with every call (D34).

**Tests**

- One engine test per method.
- A convention test: every path under `/v1` the client calls exists in the pinned `api.yaml`. The `/system` paths are in the engine's `system.yaml`, which is not copied; their engine tests hold them.

**Notes of 2026-12-29** (decided by the Implementor)

- *Not in the client:* `POST /system/v1/timers/advance`, which decision 33 keeps in the testing module, and
  `POST /process-instances/{key}/cancel`, which the adapter never needs; the tests cancel with `EngineRequests` in `adapter-testing`.
  `ZenBpmEngineWait` of the architecture's class table is S7.2.2; `status()` and `ready()`, which it needs, are here. `extendLock` comes
  with S2.2.3, whose tests need the stream.
- *The exceptions and the mark of each method came with this story*, because every method throws the one and carries the other.
  S2.1.3 tests them and adds the repetition. Decisions 7 and 34 entered `DECISIONS.md` here.
- *A page has to be asked for with a size the engine takes*, 100 at most and 1000 for the history, and is ordered by key. `everyPage`
  reads a list to its end; whether a page is the last one is asked of each partition.
- *`404` is an answer* where something is read or a variable deleted: `null`, or `false`.
- *What cannot be sent is refused at construction:* a header the JDK's client or gRPC would not take, a user in the address, an address
  that already ends with `/v1`.
- *Found: the engine decodes a path parameter twice* when it holds a percent sign. The client works around it; gap 31 in `GAPS.md`.

**Evidence.** `ZenBpmRestClientIT` (30 tests, at least one per method, which `ZenBpmRestClientTest` checks), `ZenBpmRestClientTest` (15,
with the convention test for method and path), `ZenBpmClientConfigurationTest` (44). 18 mutants, all killed: headers not sent; call after
close; a space as `+`; the percent sign; seven guards of the configuration; page size; whole seconds; a wrong path; a wrong method; the
two orders; nobody as `null`.

### S2.1.3 Error classification and retry

- [x] **Depends on:** S2.1.2.

**Instructions**

1. Port `ZenBpmErrors` and `ZenBpmCommandRetry`. The classes are those of [architecture 01, section 6](../architecture/01-architecture.md). Keep the limits of the ported class: no repeat after a `500`, none past the lock of the job.
2. Give every client method a mark, repeatable or not, from the table of D7. A call that is not repeatable fails with the outcome-unknown exception when its answer is lost, unless the connection could not be opened.
3. Map each class to an exception type of the client.
4. Add a helper that repeats a read until a predicate holds or a deadline passes, for reads behind a write (G23).

**Tests**

- Each class is produced from a real engine answer: completing a job whose instance was cancelled, failing a completed job, failing an unknown job, publishing a message nothing waits for, starting an unknown process.
- Completing a job twice is answered `201` twice.
- A repeatable call is repeated and then succeeds: stop and start an engine container of the test's own, behind the relay, during a completion.
- With a local HTTP server that takes the request and closes the connection: a start, a start at an element and a publication are sent once and fail with the outcome-unknown exception; a completion is sent again.
- A `500` is not repeated.
- Unit: a convention test fails when a client method has no mark.
- A read right after a write is found within the deadline. Record the delay seen; this measures G23.

**Notes of 2026-12-29** (decided by the Implementor)

- *Where this differs from the ported classes, decision 7 holds.* A `500` is never repeated, and the limit is a time, 30 seconds unless
  configured, instead of five attempts in under a second: an engine that restarts needs some seconds. The pause doubles from 50 ms and
  stops at a second. "Keep the limits of the ported class" holds for the two the instruction names.
- *The mark belongs to a call and not always to a method.* A failure without a delivery token spends an attempt each time, so only one
  with a token may be repeated. The mark is a parameter without a default, so a call without one does not compile; the convention test
  compares the marks with a table that has to name every method.
- *The table of section 6 is now total.* A `401`, `403`, `429` or redirect of a proxy is permanent. A `2xx` that broke off is an answer for a
  completion and an unknown outcome for a start.
- *The JDK's client sends a `GET` twice when the connection breaks, and nothing else*, measured at a local server. With the system property
  `jdk.httpclient.enableAllMethodRetry` it would repeat a start; the class comment warns of it.
- *Log messages begin here*, so decision 32 entered `DECISIONS.md`, with a range of ids per module and `LogMessageConventionTest`.

**Evidence.** `ZenBpmErrorsTest` (27 tests; each over all 24 calls where it says "every"), `ZenBpmCommandRetryTest` (9), `ZenBpmErrorsIT` (8),
`ZenBpmCommandRetryIT` (2: a completion during a restart of the engine; reads behind writes), `LogMessageConventionTest` (13). 19 mutants,
all killed; the one that let a stalled body take 20 seconds survived first, and the test now measures the time. Gap 23, on one node: 600
reads right after a write, none made again, the slowest 17 ms; a cluster was not measured.

## F2.2 The job stream

### S2.2.1 Subscribe and receive

- [x] **Depends on:** S2.1.2.

**Instructions**

1. Generate gRPC stubs from the pinned `zenbpm.proto`.
2. Port `ZenBpmJobStream`: open with `client_id` metadata, send a subscription per job type with lock duration and active-job cap, hand each `WaitingJob` to a listener, send unsubscriptions.
3. Subscriptions added while the stream is open are sent at once.

**Tests**

- A job of a subscribed type arrives with its variables and headers.
- A job of another type does not arrive.
- After an unsubscription no further job of that type arrives.
- A second stream with the same client id is refused.

**Notes of 2026-12-29** (decided by the Implementor)

- *"Connected" is the answer of the engine and no quiet time.* The ported class counts a call as taken when nothing went wrong for two
  seconds, because an earlier engine stayed silent. The pinned one sends its headers as soon as it registered the client, and ends the
  call of a refused client id without them (`JobStream` in `zenbpm/internal/grpc/server.go`). The stream therefore works with gRPC's
  `ClientCall`, which shows the headers.
- *Not taken from the source:* several subscribers per type with a check of their settings, and parked jobs. Decisions 8 and 42 leave both
  to the core. Subscribing a type again replaces its lock duration and its cap, which is sent at once.
- *The listener runs on gRPC's thread*, as section 5 of the architecture has it, and not on a timing thread as in the source. It must not
  block; what it throws is logged and does not end the call. The next message is asked for when it returned.
- *An application with an older protobuf is told so* when the stream is created (`ProtobufRuntimeCheck`, ported).
- *The class came with its reconnect*, since both are one state; S2.2.2 proves that part.

**Evidence.** `ZenBpmJobStreamIT` (6 tests), `ZenBpmJobStreamTest` (8, at a local gRPC server), `ProtobufRuntimeCheckTest` (3). 10 mutants, 9
killed: an unchanged subscription sent; a changed one not sent; the unsubscription not sent; the lock duration cut; the fixed headers
left out; the listener's exception thrown on; gRPC's limit for a message; the headers ignored; a token of `0`. One survives: without the check
that a job belongs to the current call the tests pass, because gRPC drops the messages of a cancelled call itself. The check stays
for a message gRPC was already handing over when another thread ended the call.

### S2.2.2 Reconnect

- [x] **Depends on:** S2.2.1.

**Instructions**

1. Port the reconnect logic: backoff from 1 s doubling to 30 s with jitter, every subscription re-sent, keepalive no more often than the engine allows.
2. Expose the connection state for the health indicator of S7.2.2.

**Tests**

- With a local gRPC server: the stream reconnects after the server closes the call, and re-sends its subscriptions.
- With an engine of the test's own behind the relay (S1.2.1): jobs arrive again after the container is restarted.
- With the engine: a job that is open when the stream breaks is handed out again at once after the reconnect (the relay cuts the connection, the engine keeps running), with a new token and the same `attempt`. This measures the first half of G15.

**Notes of 2026-12-29** (decided by the Implementor)

- *The state is a value*, `JobStreamState`: not opened, connecting, connected, down (since when, failed attempts, why), closed. It is
  "connected" once the engine answered the call, see S2.2.1.
- *The pauses begin again after a call that delivered a job or lasted 30 seconds*, and not after every connection: a proxy that takes each
  call and ends it would otherwise be asked every second for good.
- *A client id that is refused is part of the outage.* After a cut the engine may hold the old call for a moment. It is reported once per
  outage and tried until it is taken.
- *Keepalive stays at 330 seconds.* The public gRPC server of the engine sets no policy, so gRPC's five minutes hold.
- *The stream has one timing thread of its own*, which ends with it.

**Evidence.** `ZenBpmJobStreamReconnectTest` (13 tests, at a local gRPC server), `BackoffTest` (8), `ZenBpmJobStreamReconnectIT` (2: the
engine restarted behind the relay; the relay cut while the engine runs on). 17 mutants, 16 killed. One survives, the check that a timed
attempt finds the stream closed: it guards the moment between the attempt's start and `close()`, which no test can hold open. The mutant of
the channel's own backoff survived first and got a test. Gap 15, first half: the job came again after one second, with a lock of five
minutes, a higher token and the same `attempt`.

### S2.2.3 Lock extension

- [x] **Depends on:** S2.2.1.

**Instructions**

1. Add `extendLock(jobKey, duration, clientId, deliveryToken)` over REST. The token is required.
2. Classify `409` as a lost lock of that delivery.

**Tests**

- A job extended beyond its first lock time is not pushed to a second client.
- A job whose lock lapsed is pushed to a second client, and extending it from the first answers with a lost lock.
- A job handed out again to the same client: extending with the old token answers with a lost lock, with the new one it succeeds.
- The lock of a job whose instance was cancelled can still be extended. This measures G26.

**Notes of 2026-12-29** (decided by the Implementor)

- *The duration is sent in whole seconds, rounded up.* The engine takes no fraction of a second in an ISO 8601 duration, for a lock as for the
  pause of a failure.
- *The answer is the end of the lock on the engine's clock.* Whoever counts on it across two machines counts from the call instead.
- *Two things decision 7 rests on are tested here*, because they need a delivery: a failure that names its delivery is recorded once
  however often it is sent, and one of a superseded delivery is answered `409` while the job is still active.

**Evidence.** `ZenBpmJobLockIT` (8 tests). That the second client would have got the job is shown by another job of the same type, delivered later
and not extended, which it does get. 6 mutants, all killed: `409` not a lost lock; the token not sent; the duration not sent; a fraction
sent; a duration of zero; the call marked as not repeatable. Gap 26: the lock of a job whose instance was cancelled is extended, and with
a cap of one no other job of the type arrives meanwhile.

## Answers to the reviews of E02, 2026-12-29

Three independent reviews read the epic at its last story. They found no blocker. Every finding was checked again before it was fixed; all of
them held.

- *A job could reach the listener after the stream was closed*, when its variables were still being read at that moment, and its
  `receivedAt` was the time after the reading. The time is now taken when the job arrives, and whether its call still stands is asked last.
  `ZenBpmJobStreamTest` closes the stream while a converter reads; this also covers the check whose mutant survived in S2.2.1.
- *An `Error` out of the listener or the converter ended the call*, and with it the locks of all other jobs, once a second. It is logged
  like an exception now. One review wanted errors of the virtual machine left visible; gRPC would swallow them, so the log is where they are
  seen.
- *A repetition could begin after the lock of the job or the retry time was over*, when the pause took longer than asked or the lock was
  given up meanwhile. Both limits are asked again after the pause (`ZenBpmCommandRetryTest`). The first attempt is made in any case, and the
  comment says so.
- *A proxy that quotes a refused header put its value into an exception, a log line and the state of the stream*, against decision 34. The
  configuration takes the values out of every text the client quotes, and the decision says how far that goes.
- *A password in an address was quoted* when the address could not be parsed or its host has an underscore. An address with an `@`, a `?` or
  a `#` is not quoted any more, and an underscore is named as the reason. The address of the stream had no such check and has one now.
- *`ZenBpmRestClient.close()` waited for calls in flight*, on JDK 21 for up to the request timeout. It ends them now, as if their answer
  was lost.
- *The test that every method is called with an engine could not tell overloads apart.* It reads the calls out of the compiled tests now. All
  overloads were tested.
- *A `404` on setting or deleting a variable can come from a node that lags behind.* The engine reads first, from a follower. The methods, gap
  23 and the table of errors say so, and E06 and E08 have a note.
- *Two comments were wrong*, on what frees the lock of a failed job (the delivery token does it alone) and on what is listed without
  `includeChildProcesses` (called processes always are). `ZenBpmJobLockIT` and `ZenBpmRestClientIT` hold what is written now, the second with
  a new model, `has-child-processes.bpmn`.
- *A start or an instance without `activeElementInstances` was accepted*, though `api.yaml` promises the field. It makes the answer
  unreadable now, except for the start at an element and the list, where the engine leaves it out.
- *The filters `createdFrom` and `activityId` were missing.* Both are there. The second one finds the instances with a token that waits at the
  element or ended there, and not those that passed it (measured).
- *A `User-Agent` was accepted and never sent on the stream*, since gRPC sets its own. It is refused.
- *A text of more than 20 million characters could not be read*, a limit of Jackson's. The client's own mapper and the default converter have
  none. What becomes of a job nobody can read is left to S4.1.2.
- *The wording of gap 31, of decisions 5, 6, 7 and 34, and three counts* are corrected. Which names are still refused in gap 31 is tested, and
  so is that an `https` address and a stream without plaintext begin with a TLS handshake. A whole call over TLS is not tested.

While the mutants ran, a test of `ZenBpmErrorsTest` failed twice for a reason of its own: its retry had 100 ms of real time, and a slow first
call used them up. It runs on a clock that only the pauses move now.

28 mutants, all killed: the last look at the call; the time of receipt; an `Error` thrown on; a call that delivered not marked; the header's
value in the end of a call, in a refused subscription and in a refusal over REST; what follows a scheme; the longest value first; the
shortest one; calls not ended by `close()`, and its reason; the check after the pause, its lock, and the check before it; an address always
quoted, or whenever it cannot be parsed; the user in the stream's address; the underscore; the `User-Agent`; TLS switched off; the two
limits of Jackson; the tokens of an instance and of a start; the two filters; an overload without a test. Not covered: a call that is sent in
the moment between the mark of `close()` and its look for calls in flight, which no test can hold open.

`TZ=Etc/UTC ./mvnw clean verify` on JDK 21 (eight projects) and on Temurin 17 (six): green, 214 unit tests and 64 engine tests in
`zenbpm-client`, 27 and 8 in `zenbpm-test-container`, 77 in `adapter-testing`, none skipped.
