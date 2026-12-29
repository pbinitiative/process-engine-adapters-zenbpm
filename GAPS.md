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
