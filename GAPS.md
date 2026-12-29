# Gaps

What the Process Engine API promises, or the Camunda 8 adapter offers, and ZenBPM does not carry as it is at the pinned
commit (see [Supported engine](README.md#supported-engine)), and what the adapter does instead.

- The numbers were handed out by the draft of the plan,
  [docs/architecture/03-deviations-and-gaps.md](docs/architecture/03-deviations-and-gaps.md). A row moves here under its
  number with the story that measures it, so numbers are missing here until then. Until then the draft describes what the
  adapter is planned to do.
- A new gap takes the number after the highest one in use, here or in the draft. A number is never reused.
- Every row names the engine source it rests on and the test that measured the adapter's behaviour.
- A row whose gap is closed stays, and says which engine change closed it.

| # | Gap | Evidence in the engine | Adapter behaviour | Measured by | Engine change that would close it |
|---|---|---|---|---|---|
| 15 | Locks live in the memory of the partition leader and belong to the stream: after a leader change, an engine restart or the end of the client's stream, every open job is handed out again at once | `removeClient` in `zenbpm/internal/cluster/jobmanager/server.go`; `zenbpm/docs/reference/jobs.md` | The stream opens again by itself and subscribes every type again. The job then arrives a second time with the same `attempt` and a higher `deliveryToken`, which is how the two are told apart. *What the adapter does with the second delivery is planned:* on the instance that still holds the task it is adopted without a second handler call, elsewhere it is a new delivery. Handlers must expect repeats. | The first half, that the job comes again: `ZenBpmJobStreamReconnectIT`, for a connection that broke (the job came again one second later, with a lock of five minutes) and for a restarted engine. A leader change was not measured, the test engine is one node. The second half has no test yet. | durable locks |
| 23 | A read may be answered by a follower that has not yet seen a write of a moment ago | `zenbpm/internal/cluster/node.go`; `GAPS.md` of the VanillaBP adapter, row 20 | `ZenBpmCommandRetry.readUntil` repeats a read until it finds what was written or its time is over. Who reads behind a write has to use it; the lookups of the adapter that will are planned. | `ZenBpmCommandRetryTest`; `ZenBpmCommandRetryIT` ("what was written is found within the deadline"), on **one node**, which is its own follower: 600 reads right after a write, none had to be made again, the slowest took 17 ms. A cluster was not measured, so how long a follower lags is not known. | read-your-writes for a client |
| 31 | A path parameter with a percent sign is decoded twice: deleting the variable `a%2Fb` deletes `a/b`, and `100%` is answered `400` | `zenbpm/internal/rest/public/zz_generated.go` decodes the value the router took from the path; the router (`go-chi/chi`, `mux.go`) reads the decoded path unless the request has an escape that need not be one | the client escapes such a value to its last character, which makes the router read the path as it was sent. A name of nothing but percent signs and characters that always need an escape is still refused with `400`. A proxy that rewrites escapes undoes this. | `ZenBpmRestClientIT` ("a variable is deleted, whatever its name") | decode a path parameter once |
