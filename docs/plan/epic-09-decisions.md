# Epic 09: Decisions

**Goal.** DMN resources in `DeploymentApi`, and `EvaluateDecisionApi`.

**Done when.** A DMN table is deployed and evaluated through the API.

**Contract references.** D28, D29. G27 (closed at the pin), question 18.

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-core/.../decision/`.

## F9.1 Decisions

### S9.1.1 Deploy DMN

- [x] **Depends on:** S3.1.1.

**Instructions**

1. Send `.dmn` resources of a bundle to `POST /dmn-resource-definitions`, in the order of the bundle.
2. Add their keys to `deploymentKey`.

**Tests**

- A deployed decision is listed by the engine.
- A bundle of one BPMN and one DMN resource deploys both, and a business rule task of the process finds the decision.

**Note from E03, 2026-12-29.** `DeploymentApiImpl` refuses `.dmn` in `requireBpmn` and reads every file into a `BpmnFile`; both have to learn the second
type, and so do decision 28 and the test that refuses `b.dmn`. The check for several processes and for well-formed XML (decision 46) is for BPMN files only; whether a DMN file needs one like it is open: try what the engine makes of one that is not well-formed. Evaluating runs through
`EngineCommands.execute` (decision 41).

**Decided by the Implementor, 2026-12-30.**

- *What of a DMN file is checked before the first call.* The story says nothing, and the engine answers `201` to nearly every XML file. Options: leave it to the engine; check everything that can go wrong; check what makes a file useless or dangerous. Built the last (decision 50): a file is refused that is not well-formed or not UTF-8, has no decision
  with an id, has two decisions of one id, or has decisions that require themselves. The last one was found while building: **evaluating such a decision ends the engine's process** (gap 41).
- *D28 was wrong about version tags.* An older DMN file that is sent again is the latest one once more, also with a tag. Decision 28 and gap 18 say so now.
- *Two DMN files with one id for their `definitions`* get a new version each at every deployment, so "repeating the bundle is safe" does not hold as it does for processes. Not refused, because both can be evaluated; decision 28 and gap 18 say it.
- *The order of a bundle stays as given.* The KDoc and decision 28 say that a DMN file belongs in front of the process that asks it.
- *A key that the engine does not have* (gap 39) is passed on. A second deployment to learn the real one could put an older file on top.

**Evidence, 2026-12-30.** `DeploymentApiIT` (25 tests, 10 of them new: "a deployed DMN file is in the engine under the returned key"; "a bundle has decisions and the process that asks one, and an instance goes through its business rule task", among others), `DeploymentApiImplTest` (42), `DmnDecisionsTest` (12), `BpmnProcessesTest` (15, unchanged).
Mutants, each seen to fail: no check for a decision with an id; none for two of one id; none for a circle; no check of DMN files at all; DMN sent to the processes; the ending compared with its case; an empty id taken for one; a decision that only needs a circle named as part of it.
Gap 39 was measured by hand and is not held by a test; the row has the numbers.

**Note from E07, 2026-12-30, for S9.1.2.** The bean goes into `ZenBpmAdapterAutoConfiguration`, beside the other APIs: name `zenbpm-evaluate-decision-api`, as in the Camunda 8 starter with `zenbpm-` for `c8-` (decision 47), `@ConditionalOnMissingBean`, made from `EngineCommands` alone. `ZenBpmAutoConfigurationTest` has the
list of the names and the list of what an application can replace. The results go through the `VariablesConverter`, which can be the one for Jackson 3 (decision 31), so conversions like `asType` need a test with both.

**Note from E08, 2026-12-30, for S9.1.2.** The testing module needs nothing: `ProcessTestRuntimeApis` has no method for the evaluation of decisions, so a process test cannot reach the API through its context, and no contract suite covers it.

### S9.1.2 Evaluate

- [ ] **Depends on:** S9.1.1; the bean also needs S7.1.2.

**Instructions**

1. Implement `EvaluateDecisionApiImpl` for `DecisionByRefEvaluationCommand`: `POST /decision-definitions/{decisionId}/evaluate` with the payload; `bindingType` `latest`, or `versionTag` when the restriction `processDefinitionVersionTag` is set (D29).
2. Map the answer to `DecisionEvaluationResult` and `DecisionEvaluationOutput`, as D29 describes: `asType` converts a bare value and unwraps an object with one entry, `asMap` returns the object, `asList` returns one output per entry of a list, and `null` is no result. Do not port the result classes of the Camunda 8 adapter; its answers have another shape.
3. Register the bean in the starter, replaceable.

**Tests**

- A table with one matching rule returns its output through `asSingle().asMap()`.
- A table with a single named output returns its value through `asSingle().asType(...)`.
- A table whose single output has no name, and a literal expression with a string, return their value through `asSingle().asType(...)`.
- A `COLLECT` table with one named output returns its values through `asList()`, each with `asType(...)` and with `asMap()`; one with an unnamed output returns them with `asType(...)`; one where no rule matches returns an empty list. These hold the fix of G27.
- A `FIRST` table where no rule matches returns `null` through `asSingle().asType(...)`.
- An unknown decision fails the future with a permanent error.
- Unit: the mapping of an object with one entry, with several, of a bare string, number and boolean, of `null`, and of a list of each; `asMap` on a bare value and `asList` on an object fail.
