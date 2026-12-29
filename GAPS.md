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
| 31 | A path parameter with a percent sign is decoded twice: deleting the variable `a%2Fb` deletes `a/b`, and `100%` is answered `400` | `zenbpm/internal/rest/public/zz_generated.go` decodes the value the router took from the path; the router (`go-chi/chi`, `mux.go`) reads the decoded path unless the request has an escape that need not be one | the client escapes such a value to its last character, which makes the router read the path as it was sent. A name of nothing but percent signs and characters that always need an escape is still refused with `400`. A proxy that rewrites escapes undoes this. | `ZenBpmRestClientIT` ("a variable is deleted, whatever its name") | decode a path parameter once |
